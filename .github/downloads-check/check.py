#!/usr/bin/env python3
"""The downloads check (see .github/workflows/downloads-check.yml): the app, on the
emulator start-emulator.sh started, set up with a stand-in player (standin.py, in
front of plexamp-web's mock Plex server), a playlist downloaded, then played on
Wi-Fi, on mobile data, opened again on mobile data, with the player out of reach,
and with no connection at all, and back online again; then a new version of the
player, found with Check for updates, and signing out. What the page does is read
from the page itself, as Chrome's DevTools read it (debug builds let them:
app/src/debug); what the app asks of the server, from the stand-in's log; what
Android shows, from adb.

Prints PASS, FAIL and NOTE lines, screenshots (small JPEGs, as base64 between BEGIN
and END lines) and the app's log, and exits 1 where any check failed, or 2
(INCONCLUSIVE) where the emulator isn't as a phone would be, its connection not up
as a step needs (the workflow then starts again, once, on a fresh emulator).

    check.py APK WEB_DIR MOCK_PLEX_PY WORK_DIR
"""
import atexit
import base64
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET

import websocket  # websocket-client

PKG = "io.github.kamakazedan.plexampweb"
PLAYER = "http://10.0.2.2:8080/"
PORT = 8080
SERVER = "mock-server-1"
# A token as long as Plex's: the app takes none shorter than 8 characters, so the
# stand-in passes this on to the mock as its "t".
TOKEN = "downloads-check-token"
# The mock's playlists (see its dev/mock-plex.py): downloaded, added on mobile data
# with Wi-Fi only, and one that's never downloaded.
SUNDAY, WORKOUT, LATE = "206", "208", "207"

apk, web_dir, mock_py, work = sys.argv[1:5]
os.makedirs(work, exist_ok=True)
STANDIN_LOG = os.path.join(work, "standin.log")
HERE = os.path.dirname(os.path.abspath(__file__))
# (A copy the player's served from, so a new version of it can be made: see the end.)
web = os.path.join(work, "web")
shutil.rmtree(web, ignore_errors=True)
shutil.copytree(web_dir, web)

results = []


def say(kind, what, detail=""):
    line = f"{kind}: {what}" + (f" ({detail})" if detail else "")
    print(line, flush=True)
    results.append(line)


def check(what, ok, detail=""):
    say("PASS" if ok else "FAIL", what, "" if ok else detail)
    return ok


def note(what, detail=""):
    say("NOTE", what, detail)


def step(name):
    print(f"\n=== {name} ===", flush=True)


def adb(*args, timeout=90):
    try:
        r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
        return r.stdout
    except subprocess.TimeoutExpired:
        return ""


def sh(cmd, timeout=90):
    return adb("shell", cmd, timeout=timeout)


def wait(fn, seconds, every=1.0):
    end = time.time() + seconds
    while True:
        try:
            v = fn()
        except Exception:  # noqa: BLE001 - tried again
            v = None
        if v:
            return v
        if time.time() > end:
            return v
        time.sleep(every)


# ---------- the stand-in player and the mock Plex server ----------

procs = {}


def start_servers():
    if "mock" not in procs:
        procs["mock"] = subprocess.Popen([sys.executable, mock_py, "--quiet"], stdout=open(os.path.join(work, "mock.log"), "a"), stderr=subprocess.STDOUT)
    if "standin" not in procs:
        procs["standin"] = subprocess.Popen(
            [sys.executable, os.path.join(HERE, "standin.py"), web, str(PORT), "http://127.0.0.1:32400", STANDIN_LOG, f"{TOKEN}=t"],
            stdout=open(os.path.join(work, "standin.out"), "a"), stderr=subprocess.STDOUT,
        )
    up = wait(lambda: urllib.request.urlopen(f"http://127.0.0.1:{PORT}/pms/identity", timeout=3).status == 200, 20, 0.5)
    print(f"(the player and the mock Plex server are {'up' if up else 'NOT up'})", flush=True)


def stop_servers(say=True):
    for name in ("standin", "mock"):
        p = procs.pop(name, None)
        if p:
            p.send_signal(signal.SIGTERM)
            try:
                p.wait(10)
            except subprocess.TimeoutExpired:
                p.kill()
    if say:
        print("(the player and the mock Plex server are stopped: out of reach)", flush=True)


atexit.register(stop_servers, say=False)


def asked_since(t, part="/pms/library/parts/"):
    """What the app asked the stand-in for since `t` (paths containing `part`)."""
    seen = []
    try:
        with open(STANDIN_LOG, encoding="utf-8") as f:
            for line in f:
                r = json.loads(line)
                if r["t"] >= t and part in r["path"]:
                    seen.append(r["path"].split("?")[0])
    except FileNotFoundError:
        pass
    return seen


# ---------- the phone ----------


def default_network():
    """The phone's default connection, as Android has it: (its id, what Android says of it)."""
    out = sh("dumpsys connectivity")
    m = re.search(r"Active default network: (\S+)", out)
    if not m or not m.group(1).isdigit():
        return None, ""
    nid = m.group(1)
    i = out.find(f"NetworkAgentInfo{{network{{{nid}}}")
    block = out[i : i + 4000] if i >= 0 else ""
    j = block.find("NetworkAgentInfo{", 10)
    return nid, block[:j] if j > 0 else block


def validated(block):
    """Whether Android has a connection as working now (its capabilities, not its history)."""
    caps = re.search(r"Capabilities: ([A-Z_&]+)", block)
    return bool(caps) and "VALIDATED" in caps.group(1).split("&")


def default_is(transport):
    """Whether the default connection is `transport` (WIFI, CELLULAR), and validated (as the app needs Wi-Fi to be)."""
    nid, block = default_network()
    if not nid:
        return False
    if not block:  # (Said otherwise than this reads: taken as it comes.)
        return True
    return f"Transports: {transport}" in block and validated(block)


def networks():
    """Each connection Android has, in short (for when one won't come up)."""
    out = sh("dumpsys connectivity")
    seen = {}
    for m in re.finditer(r"NetworkAgentInfo\{network\{(\d+)\}", out):
        block = out[m.start() : m.start() + 4000]
        j = block.find("NetworkAgentInfo{", 10)
        block = block[:j] if j > 0 else block
        ni = re.search(r"ni\{([^}]*)\}", block)
        kind = re.search(r"Transports: (\w+)", block)
        seen.setdefault(m.group(1), f"{m.group(1)} {kind.group(1) if kind else '?'} ({' '.join((ni.group(1) if ni else '?').split())}, {'validated' if validated(block) else 'not validated'})")
    return "; ".join(seen.values()) or "none"


def inconclusive(why):
    """The emulator isn't as a phone would be, so the check can't go on: not the app's doing (exit 2,
    and the workflow starts again on a fresh emulator). Where a check had already failed, that
    stands (exit 1), and nothing's tried again."""
    print(f"INCONCLUSIVE: {why}", flush=True)
    for line in results:
        print(line)
    stop_servers(say=False)
    sys.exit(1 if any(line.startswith("FAIL") for line in results) else 2)


def device_reaches_standin():
    """Whether the phone itself, not the app, reaches the stand-in over its connection now."""
    got = sh(f"printf 'GET / HTTP/1.0\\r\\n\\r\\n' | nc -w 5 10.0.2.2 {PORT} | head -n 1", timeout=20)
    return got.startswith("HTTP/1.") and " 200" in got


def radios(wifi, data):
    sh(f"svc wifi {'enable' if wifi else 'disable'}")
    sh(f"svc data {'enable' if data else 'disable'}")
    time.sleep(3)
    want = "WIFI" if wifi else "CELLULAR" if data else None
    if want:
        up = wait(lambda: default_is(want), 60, 2)
        if not up and wifi:
            # (Once more, and joined by name, should the emulator's Wi-Fi not have joined its network.)
            print(f"(Wi-Fi isn't the phone's connection yet: turned off and on again; {networks()})", flush=True)
            sh("svc wifi disable")
            time.sleep(3)
            sh("svc wifi enable")
            time.sleep(5)
            sh("cmd wifi connect-network AndroidWifi open")
            up = wait(lambda: default_is(want), 90, 2)
        if not up:
            wifi_says = " ".join(sh("cmd wifi status").split())[:500]
            inconclusive(f"the emulator's {want} connection didn't come up validated (connections: {networks()}; Wi-Fi: {wifi_says})")
    else:
        wait(lambda: default_network()[0] is None, 30, 2)
    time.sleep(3)
    nid, block = default_network()
    kind = re.search(r"Transports: (\w+)", block)
    print(f"(Wi-Fi {'on' if wifi else 'off'}, mobile data {'on' if data else 'off'}; the phone's connection: {nid or 'none'}{' ' + kind.group(1) if kind else ''})", flush=True)


def ui():
    sh("uiautomator dump /sdcard/ui.xml")
    raw = sh("cat /sdcard/ui.xml")
    start, end = raw.find("<?xml"), raw.rfind("</hierarchy>")
    if start < 0 or end < 0:
        return []
    return list(ET.fromstring(raw[start : end + len("</hierarchy>")]).iter("node"))


def texts():
    return [n.get("text") or n.get("content-desc") for n in ui() if n.get("text") or n.get("content-desc")]


def tap(text=None, rid=None):
    nodes = ui()
    found = [n for n in nodes if (text is not None and (n.get("text") or "") == text) or (rid and (n.get("resource-id") or "").endswith(":id/" + rid))]
    pick = [n for n in found if n.get("clickable") == "true"] or found
    if not pick:
        print(f"(no {text or rid} on screen: it has {texts()})", flush=True)
        return False
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", pick[0].get("bounds", "")))
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    return True


def on_screen(text):
    return any(text in (n.get("text") or "") for n in ui())


def front():
    sh(f"am start -n {PKG}/.ui.MainActivity")
    time.sleep(2)


def restart_app():
    sh(f"am force-stop {PKG}")
    time.sleep(1)
    adb("logcat", "-c")
    front()


def shot(name):
    time.sleep(1.5)  # (what's just changed, drawn)
    png = os.path.join(work, f"{name}.png")
    jpg = os.path.join(work, f"{name}.jpg")
    with open(png, "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)
    try:
        from PIL import Image

        im = Image.open(png).convert("RGB")
        im.thumbnail((400, 900))
        im.save(jpg, quality=55)
        print(f"-----BEGIN SCREENSHOT {name}-----")
        print(base64.encodebytes(open(jpg, "rb").read()).decode().strip())
        print(f"-----END SCREENSHOT {name}-----", flush=True)
    except Exception as e:  # noqa: BLE001 - only for looking at
        print(f"(no screenshot: {e})")


def applog(lines=40):
    out = adb("logcat", "-d", "-v", "time", "-s", "chromium:I", "PlayerClient:I", "MainActivity:I", "WM-WorkerWrapper:I", "AndroidRuntime:E", "System.err:W")
    print("--- the app's log ---\n" + "\n".join(out.splitlines()[-lines:]) + "\n---", flush=True)


def standin_tail(lines=25):
    try:
        with open(STANDIN_LOG, encoding="utf-8") as f:
            tail = f.readlines()[-lines:]
    except FileNotFoundError:
        tail = []
    print("--- the player's last requests ---\n" + "".join(re.sub(r"X-Plex-Token=[^&\"]*", "X-Plex-Token=…", t) for t in tail) + "---", flush=True)


def media_session():
    """Our media session, as Android has it: (state, the metadata's description)."""
    out = sh("dumpsys media_session")
    at = out.find(f"package={PKG}")
    if at < 0:
        return None, None
    block = out[at : at + 4000]
    state = re.search(r"state=PlaybackState \{state=(\w+)", block) or re.search(r"state=(\d+)", block)
    meta = re.search(r"metadata: ?size=\d+, description=([^\n]*)", block)
    return (state.group(1) if state else None), (meta.group(1).strip() if meta else None)


def notification_icon():
    """Whether the app's playing notification has a picture (the cover), as Android has it."""
    out = sh("dumpsys notification --noredact")
    blocks = [b for b in out.split("NotificationRecord(") if f"pkg={PKG}" in b[:300]]
    for b in blocks:
        if "mediaPlayback" in b or "MediaStyle" in b or "android.mediaSession" in b:
            m = re.search(r"android\.largeIcon=([^\n]*)", b)
            return m.group(1).strip() if m else "none"
    return None


# ---------- the page, through Chrome's DevTools ----------


class Page:
    def __init__(self, ws_url):
        self.ws = websocket.create_connection(ws_url, timeout=90, suppress_origin=True)
        self.n = 0

    def call(self, method, **params):
        self.n += 1
        mid = self.n
        self.ws.send(json.dumps({"id": mid, "method": method, "params": params}))
        while True:
            msg = json.loads(self.ws.recv())
            if msg.get("id") == mid:
                if "error" in msg:
                    raise RuntimeError(msg["error"])
                return msg.get("result", {})

    def js(self, expr):
        r = self.call("Runtime.evaluate", expression=expr, awaitPromise=True, returnByValue=True)
        if "exceptionDetails" in r:
            d = r["exceptionDetails"]
            raise RuntimeError((d.get("exception") or {}).get("description") or d.get("text"))
        return (r.get("result") or {}).get("value")

    def close(self):
        try:
            self.ws.close()
        except Exception:  # noqa: BLE001
            pass


def page(seconds=60):
    """The player's page in the app, once it's there."""
    end = time.time() + seconds
    while time.time() < end:
        pid = sh(f"pidof {PKG}").strip()
        socks = re.findall(r"@(webview_devtools_remote_(\d+))", sh("cat /proc/net/unix"))
        sock = next((s for s, p in socks if p == pid), None)
        if sock:
            adb("forward", "--remove-all")
            adb("forward", "tcp:9222", f"localabstract:{sock}")
            try:
                targets = json.load(urllib.request.urlopen("http://127.0.0.1:9222/json/list", timeout=5))
            except Exception:  # noqa: BLE001 - tried again
                targets = []
            for t in targets:
                if t.get("type") == "page" and t.get("url", "").startswith(PLAYER) and t.get("webSocketDebuggerUrl"):
                    p = Page(t["webSocketDebuggerUrl"])
                    settle(p, max(10, end - time.time()))
                    return p
        time.sleep(2)
    print(f"(no page: sockets {socks if 'socks' in dir() else '?'}, app pid {sh(f'pidof {PKG}').strip()!r})", flush=True)
    return None


# Waits in the page for `cond` (an expression), up to `ms`.
WAIT = "const wait = async (f, ms) => { const end = Date.now() + ms; for (;;) { let v; try { v = await f(); } catch { v = null; } if (v || Date.now() > end) return v; await new Promise((r) => setTimeout(r, 250)); } };"


reloads = []


def settle(p, seconds=60):
    """Till the page has loaded, and stayed the same page for 2 s (as it can load twice as
    the app opens: the address it was asked for, then the one it's sent to)."""
    end = time.time() + seconds
    last = None
    while time.time() < end:
        try:
            now = p.js("document.readyState === 'complete' && document.querySelector('#main') ? String(performance.timeOrigin) : ''")
        except (RuntimeError, websocket.WebSocketException, OSError):
            now = ""
        if now and now == last:
            return True
        last = now
        time.sleep(2)
    return False


def in_page(p, body):
    """Runs `body` in the page; where the page reloads under it, once the page has
    settled, runs it again (each body here can be), and the reload's noted."""
    expr = f"(async () => {{ {WAIT} {body} }})()"
    for attempt in range(3):
        try:
            return p.js(expr)
        except RuntimeError as e:
            if "context" not in str(e).lower() or attempt == 2:
                raise
            where = " ".join(body.split())[:80]
            reloads.append(where)
            print(f"(the page reloaded under the check, at: {where})", flush=True)
            settle(p)
    return None


def downloads_state(p):
    return in_page(p, "const m = await import('./js/downloads.js'); return await m.refreshDownloads();")


def play_from(p, playlist, index=0):
    """Opens a playlist's page and plays its track at `index` (as a tap on it does)."""
    return in_page(
        p,
        f"""
        location.hash = '#/playlist/{playlist}';
        const rows = await wait(() => {{ const r = document.querySelectorAll('.track .track-main'); return r.length > {index} ? r : null; }}, 30000);
        if (!rows) return {{ error: 'no tracks: ' + document.body.innerText.slice(0, 300) }};
        rows[{index}].click();
        const {{ player: pl }} = await import('./js/player.js');
        await wait(() => pl.state === 'playing' && pl.time > 0.5, 20000);
        const at = pl.time;
        await new Promise((r) => setTimeout(r, 4000));
        return {{ state: pl.state, src: pl.audio.currentSrc, local: !!pl.deck.local, from: at, to: pl.time, title: pl.current?.title, rows: rows.length }};
        """,
    )


def stop_playing(p):
    try:
        in_page(p, "const { player: pl } = await import('./js/player.js'); pl.pause(); return true;")
    except Exception:  # noqa: BLE001
        pass


def from_phone(r):
    return bool(r) and r.get("local") and "/__plexamp-web-android/downloads/track/" in (r.get("src") or "")


def plays(r):
    return bool(r) and r.get("state") == "playing" and (r.get("to") or 0) > (r.get("from") or 0) + 2

def bar_cover(where):
    """The mini player's cover, for the track the player was left on (up to 15 s)."""
    if not p:
        return
    bar = in_page(
        p,
        """
        const img = () => document.querySelector('#player-bar img');
        await wait(() => img() && img().complete && img().naturalWidth > 0, 15000);
        const i = img();
        return { title: document.querySelector('#player-bar')?.innerText.split('\\n').slice(0, 2).join(' / '), img: !!i, ok: !!i && i.complete && i.naturalWidth > 0, src: i ? (i.currentSrc || i.getAttribute('src') || '').replace(/X-Plex-Token=[^&]*/, 'X-Plex-Token=…').slice(0, 200) : null };
        """,
    )
    print(f"(the mini player: {bar})")
    check(f"{where}: the mini player shows the cover of the track it was left on", bar and bar.get("ok"), json.dumps(bar))



# ---------- the checks ----------

step("The app, the player and its Plex server")
print(sh("dumpsys webviewupdate | grep -i -m3 -E 'current webview package|version'"))
adb("install", "-r", "-g", apk, timeout=300)
start_servers()
radios(wifi=True, data=True)
# (The phone itself, not the app, reaching the stand-in over its Wi-Fi before the app's asked to:
# where it can't, the emulator's Wi-Fi is up in name only.)
if sh("command -v nc").strip():
    if not wait(device_reaches_standin, 30, 3):
        inconclusive(f"the phone itself doesn't reach the stand-in at 10.0.2.2:{PORT} over its Wi-Fi (connections: {networks()})")
    print("(the phone itself reaches the stand-in over its Wi-Fi)", flush=True)
else:
    print("(no nc on the phone, so only the app tries the stand-in)", flush=True)

step("Setting up: the player's address, and signing in with a server address and token")
adb("logcat", "-c")
front()
if not wait(lambda: on_screen("Your player"), 30, 2):
    print(texts())
tap(rid="address")
sh("input text 10.0.2.2:8080")
tap("Continue")
if not check("the stand-in player is found at 10.0.2.2:8080", wait(lambda: on_screen("Other ways to sign in"), 120, 3)):
    shot("setup")
    applog()
    sys.exit(1)
tap("Other ways to sign in")
p = page(60)
if not check("the player's page can be read (debug builds let DevTools in)", p is not None):
    shot("no-page")
    applog()
    sys.exit(1)
signed = in_page(
    p,
    f"const token = {json.dumps(TOKEN)};"
    """
    if (document.querySelector('.wide-card:not(.skeleton)')) return 'ok';
    const link = await wait(() => [...document.querySelectorAll('button, a')].find((e) => e.textContent.trim() === 'Use a server address and token instead'), 30000);
    if (!link) return 'no sign-in page: ' + document.body.innerText.slice(0, 300);
    link.click();
    const form = await wait(() => document.querySelector('.login-form:not([hidden])'), 10000);
    form.querySelector('input[type=password]').value = token;
    form.requestSubmit();
    const home = await wait(() => document.querySelector('.wide-card:not(.skeleton)'), 40000);
    return home ? 'ok' : 'no Home: ' + document.body.innerText.slice(0, 300);
    """,
)
if not check("signed in through the player's own Plex proxy, Home shows", signed == "ok", signed):
    shot("sign-in")
    applog()
    sys.exit(1)
told = wait(lambda: (downloads_state(p) or {}).get("server") == SERVER, 30, 2)
check("the app's told the server downloads come from", told, json.dumps(downloads_state(p))[:300])

step("Downloading a playlist, on Wi-Fi")
added = in_page(p, f"const m = await import('./js/downloads.js'); try {{ const s = await m.addDownload('{SUNDAY}'); return {{ ok: true, n: s.playlists.length }}; }} catch (e) {{ return {{ ok: false, code: e.code, message: e.message }}; }}")
check("a playlist is added to downloads", added and added.get("ok"), json.dumps(added))
t0 = time.time()


def sunday():
    st = downloads_state(p) or {}
    pl = next((x for x in st.get("playlists", []) if x["id"] == SUNDAY), None)
    return pl if pl and pl["tracks"] > 0 and pl["saved"] >= pl["tracks"] else None


done = wait(sunday, 300, 3)
st = downloads_state(p) or {}
if not check("it's downloaded in full, in the background, on Wi-Fi", done, json.dumps(st)[:600]):
    applog(60)
    standin_tail()
print(f"(took {time.time() - t0:.0f} s; the app's state: {json.dumps(st)[:400]})")
files = sh(f"run-as {PKG} find files/downloads -type f")
tracks = [f for f in files.split() if "/tracks/" in f]
covers = [f for f in files.split() if "/covers/" in f]
check("its tracks and cover are files on the phone, under the server's own place", len(tracks) >= 9 and covers and f"servers/{SERVER}" in files, files[:800])
shot("downloaded")

# (Smart crossfades and loudness levelling, offline: the player keeps the server's
# loudness analysis of the tracks on the phone, read while it's in reach, on Wi-Fi.)
kept = in_page(
    p,
    """
    const d = await import('./js/downloads.js');
    if (!d.downloadedIds) return { error: 'this player keeps no loudness (older than 0.41.12)' };
    const ids = d.downloadedIds();
    const read = () => { const k = Object.keys(localStorage).find((x) => x.startsWith('pw.loudness.')); try { return k ? JSON.parse(localStorage.getItem(k)).t : []; } catch { return []; } };
    const all = await wait(() => { const t = new Set(read().map((e) => e[0])); return ids.length > 0 && ids.every((id) => t.has(id)); }, 60000);
    const t = new Map(read());
    return { all: !!all, ids, ended: ids.filter((id) => Array.isArray(t.get(id)?.[2])), unanalysed: ids.filter((id) => t.get(id)?.[2] === 0) };
    """,
)
print(f"(kept loudness: {kept})")
check("the loudness of the tracks on the phone is read from the server and kept on it", kept and kept.get("all") and kept.get("ended"), json.dumps(kept))

step("Playing it on Wi-Fi (Play downloads: Always)")
t0 = time.time()
r = play_from(p, SUNDAY, 0)
print(r)
check("a downloaded track plays from the phone", from_phone(r) and plays(r), json.dumps(r))
check("...with nothing of it asked of the server", not asked_since(t0), str(asked_since(t0)))
stop_playing(p)

step("On mobile data (Play downloads: On mobile data; downloads on Wi-Fi only)")
in_page(p, "const m = await import('./js/downloads.js'); await m.setDownloads({ prefer: 'mobile' }); return true;")
radios(wifi=False, data=True)
metered = wait(lambda: (downloads_state(p) or {}).get("metered") is True, 30, 2)
check("the app says the phone's on mobile data", metered, json.dumps(downloads_state(p))[:300])
t0 = time.time()
r = play_from(p, SUNDAY, 1)
print(r)
check("on mobile data, a downloaded track plays from the phone", from_phone(r) and plays(r), json.dumps(r))
check("...with nothing of it asked of the server, over mobile data", not asked_since(t0), str(asked_since(t0)))
stop_playing(p)
t0 = time.time()
added = in_page(p, f"const m = await import('./js/downloads.js'); try {{ await m.addDownload('{WORKOUT}'); return {{ ok: true }}; }} catch (e) {{ return {{ ok: false, code: e.code }}; }}")
waiting = wait(lambda: (downloads_state(p) or {}).get("status", {}).get("state") == "wifi", 30, 2)
check("a playlist added on mobile data, with Wi-Fi only, waits for Wi-Fi", added and added.get("ok") and waiting, json.dumps(downloads_state(p))[:400])
time.sleep(25)
check("...and nothing's downloaded over mobile data meanwhile", not asked_since(t0), str(asked_since(t0)))
in_page(p, f"const m = await import('./js/downloads.js'); await m.removeDownload('{WORKOUT}'); return true;")
shot("mobile-data")
p.close()

# (As on 2 December: the app opened on mobile data, and a download played at once, before
# the player's heard what's on the phone. None of it may come over mobile data.)
step("Opened again on mobile data, a downloaded track played straight away")
restart_app()
t0 = time.time()
p = page(60)
r = play_from(p, SUNDAY, 3) if p else None
print(r)
check("opened on mobile data, a downloaded track played at once plays", plays(r), json.dumps(r))
check("...with nothing of it asked of the server, over mobile data", not asked_since(t0), str(asked_since(t0)))
note(f"it played from {'the phone, as a download' if from_phone(r) else 'the server address, the app answering it from the phone' if r else '?'}")
stop_playing(p) if p else None
if p:
    p.close()

step("Opened again with the player out of reach (on Wi-Fi): the player and its Plex server stopped")
radios(wifi=True, data=True)
stop_servers()
restart_app()
time.sleep(8)
p = page(60)
shown = in_page(p, "const t = await wait(() => document.querySelector('#tabs .tab[data-tab=playlists]'), 30000); return { tabs: !!t, text: document.body.innerText.slice(0, 200) };") if p else None
shot("unreachable-open")
check("the player opens from the phone, not a blank page", shown and shown.get("tabs"), json.dumps(shown) if shown else "no page")
bar_cover("player out of reach")


def offline_checks(where):
    global p
    if not p:
        return
    listed = in_page(
        p,
        """
        document.querySelector('#tabs .tab[data-tab=playlists]').click();
        const sub = await wait(() => [...document.querySelectorAll('.page-sub')].find((e) => e.textContent.includes('On this phone')), 40000);
        const cards = [...document.querySelectorAll('.grid .card')];
        // (Each picture, once it's loaded or given up: up to 15 s.)
        await wait(() => cards.every((c) => { const i = c.querySelector('img'); return !i || (i.complete && i.naturalWidth > 0); }), 15000);
        return {
          sub: !!sub,
          titles: cards.map((c) => c.querySelector('.card-title')?.textContent),
          marked: cards.filter((c) => c.querySelector('downloaded-mark:not([hidden])')).map((c) => c.querySelector('.card-title')?.textContent),
          pictures: cards.map((c) => { const i = c.querySelector('img'); return !!i && i.complete && i.naturalWidth > 0; }),
          sources: cards.map((c) => { const i = c.querySelector('img'); return i ? (i.currentSrc || i.getAttribute('src') || '').replace(/X-Plex-Token=[^&]*/, 'X-Plex-Token=…').slice(0, 200) : 'no img'; }),
          banner: (() => { const b = document.querySelector('#banner'); return b && !b.hidden && b.getClientRects().length ? b.innerText : ''; })(),
        };
        """,
    )
    print(listed)
    check(f"{where}: Playlists has the playlist on the phone, marked as downloaded", listed and "Sunday morning" in (listed.get("marked") or []), json.dumps(listed))
    check(f"{where}: ...with its picture", listed and any(listed.get("pictures") or []), json.dumps(listed))
    shot(f"{where}-playlists")
    r = play_from(p, SUNDAY, 2)
    print(r)
    check(f"{where}: it opens, and a track plays from the phone", from_phone(r) and plays(r) and r.get("rows") == 9, json.dumps(r))
    art = in_page(
        p,
        """
        await new Promise((r) => setTimeout(r, 3000));
        const imgs = [...document.querySelectorAll('#player-bar img, .np-art img')];
        return imgs.map((i) => ({ src: i.currentSrc.replace(/X-Plex-Token=[^&]*/, 'X-Plex-Token=…'), ok: i.complete && i.naturalWidth > 0 }));
        """,
    )
    print(f"(the player's pictures: {art})")
    check(f"{where}: the playing track's cover shows", art and any(a["ok"] for a in art), json.dumps(art))
    state, meta = wait(lambda: (lambda s: s if s[0] in ("PLAYING", "3") else None)(media_session()), 15, 1) or media_session()
    check(f"{where}: the lock screen and notification say it's playing, and what", state in ("PLAYING", "3") and meta and (r or {}).get("title", "?") in meta, f"state {state}, metadata {meta}")
    icon = notification_icon()
    check(f"{where}: ...with its cover", icon not in (None, "none", "null"), f"largeIcon {icon}")
    shot(f"{where}-playing")
    stop_playing(p)


def smart_checks(where):
    """Smart crossfade and loudness levelling with the server out of reach: a downloaded
    track that dies away fades into the next from where it's quiet enough, by the
    loudness kept on the phone (not played out, the next straight after), levelled."""
    if not p:
        return
    r = in_page(
        p,
        """
        const { player: pl, levelFor } = await import('./js/player.js');
        const { keptLoudness } = await import('./js/loudness.js');
        const { followsOnAlbum } = await import('./js/transitions.js');
        const q = pl.queue;
        const i = q.findIndex((t, n) => n < q.length - 1 && keptLoudness(t)?.span?.quietFrom?.quiet != null && !followsOnAlbum(t, q[n + 1]));
        if (i < 0) return { error: 'no downloaded track with a quiet ending in the queue', kept: q.map((t) => keptLoudness(t)) };
        const k = keptLoudness(q[i]);
        pl.jump(i);
        await wait(() => pl.state === 'playing' && pl.index === i && pl.deck.local && pl.time > 0.5, 20000);
        pl.seek(Math.max(0, k.span.quietFrom.quiet - 3));
        const change = await wait(() => (pl.index === i && pl.transition ? { kind: pl.transition.plan.kind, why: pl.transition.plan.why, at: pl.transition.plan.at, fade: pl.transition.plan.fade, local: !!pl.deck.local, level: pl.deck.level } : null), 25000);
        const out = { i, title: q[i].title, quiet: k.span.quietFrom.quiet, end: k.span.end, gains: k.gains, expected: k.gains ? levelFor(k.gains, pl.albumOrder(i)) : null, levelling: pl.levelling, change, fades: (await import('./js/state.js')).app.settings.fades };
        pl.pause();
        return out;
        """,
    )
    print(f"({where}, Smart: {r})")
    ch = (r or {}).get("change") or {}
    check(
        f"{where}: Smart crossfade fades a downloaded track into the next from where it's quiet enough, by its loudness kept on the phone",
        ch.get("kind") == "fade" and ch.get("why") == "quiet" and abs((ch.get("at") or 0) - (r or {}).get("quiet", -9)) < 0.05 and ch.get("local"),
        json.dumps(r),
    )
    check(
        f"{where}: ...and levels it by its kept gains",
        (r or {}).get("expected") is not None and abs((ch.get("level") or 0) - r["expected"]) < 0.01,
        json.dumps(r),
    )


offline_checks("player out of reach")
smart_checks("player out of reach")
applog(30)
standin_tail()
if p:
    p.close()

step("Opened again with no connection at all (Wi-Fi and mobile data off)")
radios(wifi=False, data=False)
restart_app()
time.sleep(8)
p = page(60)
shown = in_page(p, "const t = await wait(() => document.querySelector('#tabs .tab[data-tab=playlists]'), 30000); return { tabs: !!t, text: document.body.innerText.slice(0, 200) };") if p else None
shot("offline-open")
check("offline: the player opens from the phone, not a blank page", shown and shown.get("tabs"), json.dumps(shown) if shown else "no page")
bar_cover("offline")
offline_checks("offline")
smart_checks("offline")
applog(30)

step("Back online: the connection and the player back")
radios(wifi=True, data=True)
start_servers()
if p:
    back = wait(lambda: in_page(p, "const m = await import('./js/connection.js'); return !m.connection.lost;"), 120, 5)
    banner = in_page(p, "const b = document.querySelector('#banner'); return b && !b.hidden && b.getClientRects().length ? b.innerText : '';")
    check("back online, the player says it's connected again (the banner goes)", back and not banner.strip(), f"lost still: {not back}, banner {banner!r}")
    t0 = time.time()
    r = play_from(p, LATE, 0)
    print(r)
    check("...and a track that isn't downloaded plays from the server", r and not r.get("local") and plays(r) and asked_since(t0), json.dumps(r))
    stop_playing(p)
    shot("back-online")
applog(40)
standin_tail()

# (Each fix to the player reaches the phone this way: Settings › About's Check for
# updates, as the app does by itself on Wi-Fi when it opens and every few hours.)
step("A new version of the player, found with Check for updates in Settings › About")
if p:
    plex_js = os.path.join(web, "js", "plex.js")
    code = open(plex_js, encoding="utf-8").read()
    NEW_VERSION = "0.41.99"
    changed = re.sub(r"(APP_INFO = \{[^}]*version: ')[^']+(')", lambda m: m.group(1) + NEW_VERSION + m.group(2), code, count=1)
    open(plex_js, "w", encoding="utf-8").write(changed)
    print(f"(the stand-in player's version is now {NEW_VERSION}: {changed != code})")
    try:
        answer = p.js("(async () => { const m = await import('./js/androidapp.js'); return await m.checkForUpdates(); })()")
    except RuntimeError as e:  # (the page reloads onto the new version as it asks)
        answer = f"the page went to the new version as it asked ({e})"
    print(f"(Check for updates: {answer})")
    version = lambda: in_page(p, "const m = await import('./js/plex.js'); return m.APP_INFO.version;")
    moved = wait(lambda: version() == NEW_VERSION, 120, 3)
    check("Check for updates finds the player's new version, and the page moves to it straight away", moved, f"the page is on {version()}; Check for updates said {answer}")
    shot("new-version")

step("Signing out in the player")
if p:
    try:
        in_page(p, "const m = await import('./js/state.js'); setTimeout(() => m.signOut(), 0); return true;")
    except Exception as e:  # noqa: BLE001 - the page goes as it signs out
        print(f"(signing out: {e})")
    back = wait(lambda: on_screen("Other ways to sign in"), 60, 3)
    shot("signed-out")
    check("signing out in the player brings back the app's own sign-in", back, str(texts())[:300])
    left = wait(lambda: not [f for f in sh(f"run-as {PKG} find files/downloads -type f").split() if "/tracks/" in f or "/covers/" in f], 30, 2)
    check("...and the downloads go from the phone with it", left, sh(f"run-as {PKG} find files/downloads -type f")[:600])
    p.close()

print("\n=== Results ===")
for line in results:
    print(line)
if reloads:
    print(f"(the page reloaded under the check {len(reloads)} time(s): {reloads})")
stop_servers(say=False)
sys.exit(1 if any(line.startswith("FAIL") for line in results) else 0)
