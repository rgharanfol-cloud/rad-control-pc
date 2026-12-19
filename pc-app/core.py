"""Rad Control - PC server core (UDP). No GUI imports here."""
import base64, json, os, socket, subprocess, sys, threading, time, webbrowser

PORT = 48620
PROTO = "RADC1"
STORE = os.path.join(os.path.expanduser("~"), ".radcontrol.json")

ACTIONS = [
    ("none", "Do nothing"), ("playpause", "Play / Pause"), ("volup", "Volume up"),
    ("voldown", "Volume down"), ("mute", "Mute"), ("next", "Next track"),
    ("prev", "Previous track"), ("screenshot", "Screenshot (Win+Shift+S)"),
    ("desktop", "Show desktop"), ("taskview", "Task view"), ("alttab", "Alt+Tab"),
    ("lock", "Lock PC"), ("program", "Run program / command"), ("url", "Open website"),
]

DEFAULT_CFG = {
    "macros": {"1": ["playpause", ""], "2": ["volup", ""], "3": ["voldown", ""],
               "4": ["screenshot", ""], "5": ["mute", ""]},
    "enter_after_type": False, "break_min": 50, "hr_limit": 110, "dim": False,
    "autolock": False, "lock_after": 45, "speed": 1.0, "invert_scroll": False,
}


def lock_pc():
    try:
        if sys.platform == "win32":
            import ctypes
            ctypes.windll.user32.LockWorkStation()
        elif sys.platform == "darwin":
            subprocess.Popen(["pmset", "displaysleepnow"])
        else:
            subprocess.Popen(["loginctl", "lock-session"])
    except Exception:
        pass


def _ps(cmd):
    flags = 0x08000000 if sys.platform == "win32" else 0
    return subprocess.run(["powershell", "-NoProfile", "-Command", cmd], capture_output=True,
                          text=True, timeout=10, creationflags=flags).stdout.strip()


def get_brightness():
    try:
        return int(_ps("(Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness).CurrentBrightness"))
    except Exception:
        return None


def set_brightness(v):
    try:
        _ps(f"(Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods).WmiSetBrightness(1,{int(v)})")
    except Exception:
        pass


class Server:
    def __init__(self, backend, on_request=None, store_path=STORE, game_factory=None):
        self.backend = backend
        self.on_request = on_request
        self.on_laser = None
        self.game_factory = game_factory
        self.store_path = store_path
        self.enabled = True
        self.pc_name = socket.gethostname().replace("|", "_")
        self.devices = {}
        self.cfg = json.loads(json.dumps(DEFAULT_CFG))
        self.last_seen = {}
        self.ever = {}
        self.said_bye = set()
        self.addr = {}
        self.hr = {}                 # id -> (bpm, time)
        self.game_kind = None
        self._game = None
        self._last_game = 0.0
        self._seen_text = {}
        self._asked = set()
        self._rem_x = self._rem_y = 0.0
        self._sock = None
        self._running = False
        self._load()
        self.speed = float(self.cfg["speed"])
        self.invert_scroll = bool(self.cfg["invert_scroll"])

    # ---------- persistence ----------
    def _load(self):
        try:
            with open(self.store_path, "r", encoding="utf-8") as f:
                d = json.load(f)
            self.devices = d.get("devices", {})
            self.cfg.update(d.get("cfg", {}))
        except Exception:
            self.devices = {}

    def save(self):
        self.cfg["speed"] = self.speed
        self.cfg["invert_scroll"] = self.invert_scroll
        try:
            with open(self.store_path, "w", encoding="utf-8") as f:
                json.dump({"devices": self.devices, "cfg": self.cfg}, f)
        except Exception:
            pass

    _save = save

    def decide(self, dev_id, allow):
        name = self.devices.get(dev_id, {}).get("name", "watch")
        self.devices[dev_id] = {"name": name, "allowed": bool(allow)}
        self.save()

    def forget(self, dev_id):
        self.devices.pop(dev_id, None)
        self._asked.discard(dev_id)
        self.save()

    def connected(self):
        now = time.time()
        return [(i, self.devices[i]["name"]) for i, t in self.last_seen.items()
                if now - t < 5 and self.devices.get(i, {}).get("allowed")]

    def away_seconds(self):
        """Seconds since an allowed watch vanished without saying goodbye (0 = present)."""
        if self.connected():
            return 0
        now = time.time()
        worst = 0
        for i, t in self.ever.items():
            if i in self.said_bye or not self.devices.get(i, {}).get("allowed"):
                continue
            worst = max(worst, now - t)
        return worst

    def current_bpm(self):
        now = time.time()
        for i, (bpm, t) in self.hr.items():
            if now - t < 20:
                return bpm
        return None

    # ---------- network ----------
    def start(self):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("0.0.0.0", PORT))
        s.settimeout(0.5)
        self._sock = s
        self._running = True
        threading.Thread(target=self._loop, daemon=True).start()

    def stop(self):
        self._running = False
        self.release_game()
        if self._sock:
            self._sock.close()

    def _loop(self):
        while self._running:
            try:
                data, addr = self._sock.recvfrom(2048)
            except socket.timeout:
                continue
            except OSError:
                break
            try:
                self.handle(data.decode("utf-8", "ignore"), addr)
            except Exception:
                pass

    def _reply(self, addr, state):
        try:
            self._sock.sendto(f"{PROTO}|ACK|{self.pc_name}|{state}".encode(), addr)
        except Exception:
            pass

    def notify_watch(self, text, buzz_ms=400):
        """Show a message + vibrate on every connected watch."""
        for dev_id, _ in self.connected():
            a = self.addr.get(dev_id)
            if not a:
                continue
            try:
                self._sock.sendto(f"{PROTO}|CMD|MSG|{text}".encode("utf-8"), a)
                self._sock.sendto(f"{PROTO}|CMD|BUZZ|{buzz_ms}".encode(), a)
            except Exception:
                pass

    # ---------- game ----------
    def _get_game(self):
        if self._game is None and self.game_factory:
            self._game = self.game_factory(self.backend)
            self.game_kind = getattr(self._game, "kind", "?")
        return self._game

    def release_game(self):
        if self._game:
            try:
                self._game.release()
            except Exception:
                pass

    def tick(self):
        if self._game and time.time() - self._last_game > 1.5:
            self.release_game()

    # ---------- packet handling ----------
    def handle(self, text, addr):
        p = text.strip().split("|")
        if len(p) < 3 or p[0] != PROTO:
            return
        dev_id, cmd = p[1], p[2]
        info = self.devices.get(dev_id)
        if cmd == "HELLO":
            name = p[3] if len(p) > 3 else "watch"
            if info is None:
                self.devices[dev_id] = info = {"name": name, "allowed": None}
            else:
                info["name"] = name
            self.addr[dev_id] = addr
            if info["allowed"] is True:
                self.last_seen[dev_id] = self.ever[dev_id] = time.time()
                self.said_bye.discard(dev_id)
                self._reply(addr, "OK")
            elif info["allowed"] is False:
                self._reply(addr, "DENIED")
            else:
                self._reply(addr, "PENDING")
                if dev_id not in self._asked:
                    self._asked.add(dev_id)
                    if self.on_request:
                        self.on_request(dev_id, name)
            return
        if not info or info.get("allowed") is not True:
            return
        self.addr[dev_id] = addr
        if cmd == "BYE":
            self.said_bye.add(dev_id)
            self.last_seen.pop(dev_id, None)
            return
        self.last_seen[dev_id] = self.ever[dev_id] = time.time()
        self.said_bye.discard(dev_id)
        if cmd == "H" and len(p) >= 4:
            self.hr[dev_id] = (int(p[3]), time.time())
            return
        if not self.enabled:
            return
        b = self.backend
        if cmd == "M" and len(p) >= 5:
            self._rem_x += int(p[3]) * self.speed
            self._rem_y += int(p[4]) * self.speed
            ix, iy = int(self._rem_x), int(self._rem_y)
            self._rem_x -= ix
            self._rem_y -= iy
            if ix or iy:
                b.move(ix, iy)
        elif cmd == "C" and len(p) >= 4:
            b.click("left" if p[3] == "L" else "right")
        elif cmd == "B" and len(p) >= 4:
            b.button("left", p[3] == "1")
        elif cmd == "S" and len(p) >= 4:
            n = int(p[3])
            b.scroll(-n if self.invert_scroll else n)
        elif cmd == "K" and len(p) >= 4:
            b.key(p[3])
        elif cmd == "L" and len(p) >= 4:
            if self.on_laser:
                self.on_laser(p[3] == "1")
        elif cmd == "G" and len(p) >= 4:
            act, arg = self.cfg["macros"].get(p[3], ["none", ""])
            if act != "none":
                b.action(act, arg)
        elif cmd == "T" and len(p) >= 5:
            seen = self._seen_text.setdefault(dev_id, [])
            if p[3] in seen:
                return
            seen.append(p[3])
            del seen[:-20]
            txt = base64.b64decode(p[4]).decode("utf-8", "ignore")
            b.type_text(txt)
            if self.cfg.get("enter_after_type"):
                b.key("ENTER")
        elif cmd == "MD" and len(p) >= 4:
            if p[3] != "game":
                self.release_game()
        elif cmd == "J" and len(p) >= 5:
            g = self._get_game()
            if g:
                self._last_game = time.time()
                g.stick(int(p[3]) / 100.0, int(p[4]) / 100.0)
        elif cmd == "P" and len(p) >= 4:
            g = self._get_game()
            if g:
                self._last_game = time.time()
                if p[3] == "F":
                    g.fire()
                elif len(p) >= 5:
                    g.button(p[3], p[4] == "1")


# ====================== real backends ======================
class PynputBackend:
    def __init__(self):
        from pynput.mouse import Controller, Button
        from pynput.keyboard import Controller as KC, Key
        self._m = Controller()
        self._B = Button
        self.kb = KC()
        self.K = Key
        self._keys = {"NEXT": Key.right, "PREV": Key.left, "START": Key.f5, "END": Key.esc,
                      "ENTER": Key.enter, "BKSP": Key.backspace, "BLACK": "b"}

    def position(self):
        return self._m.position

    def move(self, dx, dy):
        self._m.move(dx, dy)

    def click(self, which):
        self._m.click(self._B.left if which == "left" else self._B.right)

    def button(self, which, down):
        b = self._B.left if which == "left" else self._B.right
        (self._m.press if down else self._m.release)(b)

    def scroll(self, n):
        self._m.scroll(0, n)

    def key(self, name):
        k = self._keys.get(name)
        if k is not None:
            self.kb.tap(k)

    def type_text(self, text):
        self.kb.type(text)

    def _combo(self, *keys):
        with self.kb.pressed(*keys[:-1]):
            self.kb.tap(keys[-1])

    def action(self, name, arg=""):
        K = self.K
        simple = {"playpause": K.media_play_pause, "volup": K.media_volume_up,
                  "voldown": K.media_volume_down, "mute": K.media_volume_mute,
                  "next": K.media_next, "prev": K.media_previous}
        if name in simple:
            self.kb.tap(simple[name])
        elif name == "screenshot":
            self._combo(K.cmd, K.shift, "s")
        elif name == "desktop":
            self._combo(K.cmd, "d")
        elif name == "taskview":
            self._combo(K.cmd, K.tab)
        elif name == "alttab":
            self._combo(K.alt, K.tab)
        elif name == "lock":
            lock_pc()
        elif name == "program" and arg:
            subprocess.Popen(arg, shell=True)
        elif name == "url" and arg:
            webbrowser.open(arg if "://" in arg else "https://" + arg)


class KeyboardGame:
    kind = "keyboard mode (WASD / Space / E Q R / left click)"

    def __init__(self, backend):
        self.b = backend
        self.stick_keys = set()
        self.btn_keys = set()

    def stick(self, x, y):
        want = set()
        if x < -0.4: want.add("a")
        if x > 0.4: want.add("d")
        if y > 0.4: want.add("w")
        if y < -0.4: want.add("s")
        for k in self.stick_keys - want: self.b.kb.release(k)
        for k in want - self.stick_keys: self.b.kb.press(k)
        self.stick_keys = want

    def button(self, name, down):
        k = {"A": self.b.K.space, "B": "e", "X": "q", "Y": "r"}.get(name)
        if k is None:
            return
        if down and k not in self.btn_keys:
            self.b.kb.press(k); self.btn_keys.add(k)
        elif not down and k in self.btn_keys:
            self.b.kb.release(k); self.btn_keys.discard(k)

    def fire(self):
        self.b.click("left")

    def release(self):
        for k in self.stick_keys | self.btn_keys:
            self.b.kb.release(k)
        self.stick_keys = set(); self.btn_keys = set()


class PadGame:
    kind = "virtual Xbox 360 gamepad"

    def __init__(self, backend):
        import vgamepad as vg
        self.pad = vg.VX360Gamepad()
        B = vg.XUSB_BUTTON
        self.map = {"A": B.XUSB_GAMEPAD_A, "B": B.XUSB_GAMEPAD_B,
                    "X": B.XUSB_GAMEPAD_X, "Y": B.XUSB_GAMEPAD_Y}

    def stick(self, x, y):
        self.pad.left_joystick_float(x_value_float=x, y_value_float=y)
        self.pad.update()

    def button(self, name, down):
        b = self.map.get(name)
        if b is None:
            return
        (self.pad.press_button if down else self.pad.release_button)(button=b)
        self.pad.update()

    def fire(self):
        self.pad.right_trigger_float(value_float=1.0)
        self.pad.update()
        threading.Timer(0.12, self._unfire).start()

    def _unfire(self):
        self.pad.right_trigger_float(value_float=0.0)
        self.pad.update()

    def release(self):
        self.pad.reset()
        self.pad.update()


def make_game(backend):
    try:
        return PadGame(backend)
    except Exception:
        return KeyboardGame(backend)
