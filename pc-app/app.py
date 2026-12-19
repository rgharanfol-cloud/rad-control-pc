"""Rad Control - PC app (tkinter GUI)."""
import os, queue, socket, sys, time, tkinter as tk
from tkinter import messagebox, ttk

from core import (ACTIONS, PORT, PynputBackend, Server, get_brightness, lock_pc,
                  make_game, set_brightness)

RED, BG, PANEL, FG = "#e10600", "#0b0b0b", "#161616", "#e8e8e8"


def res(path):
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, path)


def local_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "?"


class Laser:
    """Red dot that follows the cursor (click-through) for presentations."""
    def __init__(self, root, backend):
        self.root, self.backend, self.win = root, backend, None

    def set(self, on):
        if on and not self.win:
            w = tk.Toplevel(self.root)
            w.overrideredirect(True)
            w.attributes("-topmost", True)
            w.configure(bg="black")
            try:
                w.attributes("-transparentcolor", "black")
            except Exception:
                pass
            c = tk.Canvas(w, width=44, height=44, bg="black", highlightthickness=0)
            c.pack()
            c.create_oval(4, 4, 40, 40, fill="#ff1a1a", outline="#ff9a9a", width=2)
            w.update_idletasks()
            try:
                import ctypes
                u = ctypes.windll.user32
                hwnd = u.GetParent(w.winfo_id())
                u.SetWindowLongW(hwnd, -20, u.GetWindowLongW(hwnd, -20) | 0x80000 | 0x20)
            except Exception:
                pass
            self.win = w
            self._follow()
        elif not on and self.win:
            self.win.destroy()
            self.win = None

    def _follow(self):
        if self.win:
            x, y = self.backend.position()
            self.win.geometry(f"44x44+{int(x) - 22}+{int(y) - 22}")
            self.root.after(16, self._follow)


def main():
    try:
        import ctypes
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        pass
    q = queue.Queue()
    backend = PynputBackend()
    server = Server(backend, on_request=lambda i, n: q.put(("request", i, n)), game_factory=make_game)
    server.on_laser = lambda on: q.put(("laser", on))
    server.start()
    cfg = server.cfg

    root = tk.Tk()
    root.title("Rad Control")
    root.configure(bg=BG)
    root.geometry("460x720")
    root.resizable(False, False)
    try:
        root.iconbitmap(res("assets/icon.ico"))
    except Exception:
        pass
    st = ttk.Style(root)
    st.theme_use("clam")
    st.configure("TNotebook", background=BG, borderwidth=0)
    st.configure("TNotebook.Tab", background=PANEL, foreground=FG, padding=(10, 6), borderwidth=0)
    st.map("TNotebook.Tab", background=[("selected", RED)], foreground=[("selected", "white")])
    st.configure("TCombobox", fieldbackground=PANEL, background=PANEL, foreground=FG)

    try:
        from PIL import Image, ImageTk
        logo = ImageTk.PhotoImage(Image.open(res("assets/logo.png")).resize((120, 120)))
        tk.Label(root, image=logo, bg=BG).pack(pady=(10, 0))
        root.logo = logo
    except Exception:
        pass
    tk.Label(root, text="RAD CONTROL", fg=RED, bg=BG, font=("Segoe UI", 18, "bold")).pack()
    status = tk.Label(root, text="Waiting for watch...", fg="#999", bg=BG, font=("Segoe UI", 11))
    status.pack()
    tk.Label(root, text=f"PC: {socket.gethostname()}   IP: {local_ip()}   Port: {PORT}",
             fg="#666", bg=BG, font=("Segoe UI", 9)).pack(pady=(0, 6))

    nb = ttk.Notebook(root)
    nb.pack(fill="both", expand=True, padx=10, pady=(0, 10))

    def tab(title):
        f = tk.Frame(nb, bg=PANEL, padx=14, pady=10)
        nb.add(f, text=title)
        return f

    def lab(parent, text, **kw):
        return tk.Label(parent, text=text, bg=PANEL, fg=kw.pop("fg", FG), justify="left",
                        anchor="w", **kw)

    def check(parent, text, var):
        return tk.Checkbutton(parent, text=text, variable=var, bg=PANEL, fg=FG, selectcolor=BG,
                              activebackground=PANEL, activeforeground=FG)

    def spin(parent, var, lo, hi, w=5):
        return tk.Spinbox(parent, from_=lo, to=hi, textvariable=var, width=w, bg=BG, fg=FG,
                          buttonbackground=PANEL, insertbackground=FG)

    def bind(var, key, cast=lambda v: v, attr=None):
        def cb(*_):
            try:
                val = cast(var.get())
            except Exception:
                return
            cfg[key] = val
            if attr:
                setattr(server, attr, val)
            server.save()
        var.trace_add("write", cb)

    # ---------- General ----------
    g = tab("General")
    en = tk.BooleanVar(value=True)
    check(g, "Control enabled", en).pack(anchor="w")
    en.trace_add("write", lambda *_: setattr(server, "enabled", en.get()))
    inv = tk.BooleanVar(value=server.invert_scroll)
    check(g, "Invert scroll direction", inv).pack(anchor="w")
    bind(inv, "invert_scroll", bool, "invert_scroll")
    lab(g, "Cursor speed multiplier").pack(anchor="w", pady=(8, 0))
    spv = tk.DoubleVar(value=server.speed)
    tk.Scale(g, from_=0.3, to=3.0, resolution=0.1, orient="horizontal", variable=spv, bg=PANEL,
             fg=FG, troughcolor=BG, highlightthickness=0, activebackground=RED).pack(fill="x")
    bind(spv, "speed", float, "speed")
    lab(g, "Known watches", font=("Segoe UI", 11, "bold")).pack(anchor="w", pady=(10, 2))
    lb = tk.Listbox(g, height=4, bg=BG, fg=FG, selectbackground=RED, borderwidth=0, highlightthickness=0)
    lb.pack(fill="x")
    ids = []

    def refresh_list():
        ids.clear()
        lb.delete(0, "end")
        for i, d in server.devices.items():
            ids.append(i)
            lb.insert("end", f"{d['name']}  -  {'allowed' if d['allowed'] else 'blocked'}")

    def forget():
        sel = lb.curselection()
        if sel:
            server.forget(ids[sel[0]])
            refresh_list()

    tk.Button(g, text="Forget selected", command=forget, bg="#222", fg=FG, relief="flat",
              activebackground=RED).pack(pady=6, anchor="w")
    al = tk.BooleanVar(value=cfg["autolock"])
    check(g, "Auto-lock PC when I walk away with the watch", al).pack(anchor="w", pady=(8, 0))
    bind(al, "autolock", bool)
    r = tk.Frame(g, bg=PANEL)
    r.pack(anchor="w")
    lab(r, "Lock after").pack(side="left")
    lv = tk.IntVar(value=cfg["lock_after"])
    spin(r, lv, 10, 600).pack(side="left", padx=4)
    lab(r, "seconds").pack(side="left")
    bind(lv, "lock_after", int)
    lab(g, "Needs 'Background link' ON in the watch Settings.\nWindows can't be unlocked automatically.",
        fg="#777", font=("Segoe UI", 8)).pack(anchor="w", pady=(2, 0))

    # ---------- Macros ----------
    m = tab("Macros")
    lab(m, "Switch the watch to 'Macros' mode, then pinch N times\n(or tap the number on the watch).").pack(anchor="w", pady=(0, 8))
    labels = [l for _, l in ACTIONS]
    k2l = dict(ACTIONS)
    l2k = {l: k for k, l in ACTIONS}
    for n in range(1, 6):
        act, arg = cfg["macros"].get(str(n), ["none", ""])
        row = tk.Frame(m, bg=PANEL)
        row.pack(fill="x", pady=3)
        lab(row, f"{n} pinch{'es' if n > 1 else ''}", width=10).pack(side="left")
        v = tk.StringVar(value=k2l.get(act, "Do nothing"))
        a = tk.StringVar(value=arg)
        cb = ttk.Combobox(row, values=labels, textvariable=v, state="readonly", width=24)
        cb.pack(side="left")
        tk.Entry(row, textvariable=a, bg=BG, fg=FG, insertbackground=FG, width=16).pack(side="left", padx=6)

        def save_macro(*_, n=n, v=v, a=a):
            cfg["macros"][str(n)] = [l2k.get(v.get(), "none"), a.get()]
            server.save()
        cb.bind("<<ComboboxSelected>>", save_macro)
        a.trace_add("write", save_macro)
    lab(m, "Text box = program path / command, or website address\n(only for 'Run program' and 'Open website').",
        fg="#777", font=("Segoe UI", 8)).pack(anchor="w", pady=8)

    # ---------- Health ----------
    h = tab("Health")
    bpm_label = tk.Label(h, text="-- bpm", fg=RED, bg=PANEL, font=("Segoe UI", 28, "bold"))
    bpm_label.pack(pady=(4, 8))
    for text, key, lo, hi in [("Break reminder every (minutes)", "break_min", 5, 240),
                              ("High heart-rate alert above (bpm)", "hr_limit", 80, 200)]:
        r = tk.Frame(h, bg=PANEL)
        r.pack(anchor="w", pady=3)
        lab(r, text, width=32).pack(side="left")
        var = tk.IntVar(value=cfg[key])
        spin(r, var, lo, hi).pack(side="left")
        bind(var, key, int)
    dim = tk.BooleanVar(value=cfg["dim"])
    check(h, "Dim the screen for 2 minutes at a break (laptops)", dim).pack(anchor="w", pady=4)
    bind(dim, "dim", bool)
    tk.Button(h, text="Test: buzz the watch", bg="#222", fg=FG, relief="flat", activebackground=RED,
              command=lambda: server.notify_watch("Test from PC")).pack(anchor="w", pady=6)
    lab(h, "Heart rate comes from the watch (turn it on in the watch Health page).\nIt's a simple threshold alert - not a medical stress measurement.",
        fg="#777", font=("Segoe UI", 8)).pack(anchor="w")

    # ---------- Game ----------
    gm = tab("Game")
    game_info = lab(gm, "Open 'Game' on the watch.\nTilt your wrist = stick / WASD\nPinch = fire (right trigger / left click)\nA B X Y buttons on the watch screen.\n\nIf the ViGEmBus driver + 'vgamepad' are installed, a virtual Xbox\ngamepad is used; otherwise keyboard keys are sent.")
    game_info.pack(anchor="w")
    game_kind = lab(gm, "Output: (starts when you enter Game mode)", fg=RED)
    game_kind.pack(anchor="w", pady=10)

    # ---------- Voice ----------
    vt = tab("Voice")
    ent = tk.BooleanVar(value=cfg["enter_after_type"])
    check(vt, "Press Enter after typing", ent).pack(anchor="w")
    bind(ent, "enter_after_type", bool)
    lab(vt, "Open 'Voice' on the watch, tap Speak, talk.\nThe text is typed wherever your cursor is.\nPersian and English are supported (switch on the watch).").pack(anchor="w", pady=8)

    # ---------- runtime ----------
    laser = Laser(root, backend)
    state = {"work_start": None, "last_hr_alert": 0, "high_since": None, "locked": False,
             "dim_orig": None}

    def toast(text):
        w = tk.Toplevel(root)
        w.overrideredirect(True)
        w.attributes("-topmost", True)
        w.configure(bg=RED)
        tk.Label(w, text=text, fg="white", bg=RED, font=("Segoe UI", 14, "bold"),
                 padx=24, pady=16).pack()
        w.update_idletasks()
        w.geometry(f"+{root.winfo_screenwidth() - w.winfo_width() - 24}+24")
        root.after(12000, w.destroy)

    def alert(text):
        toast(text)
        server.notify_watch(text)
        if cfg["dim"] and state["dim_orig"] is None:
            state["dim_orig"] = get_brightness()
            if state["dim_orig"]:
                set_brightness(max(10, state["dim_orig"] // 3))
                root.after(120000, undim)

    def undim():
        if state["dim_orig"]:
            set_brightness(state["dim_orig"])
        state["dim_orig"] = None

    def poll():
        try:
            while True:
                item = q.get_nowait()
                if item[0] == "request":
                    ok = messagebox.askyesno("Rad Control", f"Allow watch '{item[2]}' to control this PC?")
                    server.decide(item[1], ok)
                    refresh_list()
                elif item[0] == "laser":
                    laser.set(item[1])
        except queue.Empty:
            pass
        server.tick()
        now = time.time()
        c = server.connected()
        if c:
            status.config(text="● Connected: " + ", ".join(n for _, n in c), fg="#31d158")
            state["locked"] = False
            if state["work_start"] is None:
                state["work_start"] = now
            elif now - state["work_start"] > cfg["break_min"] * 60:
                state["work_start"] = now
                alert("Time for a break! Stand up and stretch.")
        else:
            status.config(text="Waiting for watch...", fg="#999")
            state["work_start"] = None
            laser.set(False)
            if cfg["autolock"] and not state["locked"] and server.away_seconds() > cfg["lock_after"]:
                state["locked"] = True
                lock_pc()
        bpm = server.current_bpm()
        bpm_label.config(text=f"{bpm} bpm" if bpm else "-- bpm")
        if bpm and bpm > cfg["hr_limit"]:
            state["high_since"] = state["high_since"] or now
            if now - state["high_since"] > 120 and now - state["last_hr_alert"] > 900:
                state["last_hr_alert"] = now
                alert(f"Heart rate {bpm} bpm for a while - take a breather.")
        else:
            state["high_since"] = None
        if server.game_kind:
            game_kind.config(text="Output: " + server.game_kind)
        root.after(300, poll)

    refresh_list()
    poll()
    root.protocol("WM_DELETE_WINDOW", lambda: (laser.set(False), server.stop(), root.destroy()))
    root.mainloop()


if __name__ == "__main__":
    main()
