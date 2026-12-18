#!/usr/bin/env python3
"""TV idle manager:
- Idle >= 5 min (300s) and no audio/video playing -> enter screensaver (/saver)
- Idle >= 15 min (900s) and no audio/video playing -> DPMS display sleep (wakes on mouse click/move)
"""
import os, time, json, subprocess, urllib.request as U

ENV = dict(os.environ)
ENV["DISPLAY"] = ":0"
ENV.setdefault("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")

SAVER_SEC = 300   # 5 minutes
SLEEP_SEC = 900   # 15 minutes

def get_idle_sec():
    try:
        ms = int(subprocess.check_output(["xprintidle"], env=ENV, text=True, timeout=3).strip())
        return ms / 1000.0
    except Exception:
        return 0.0

def is_playing_audio():
    try:
        out = subprocess.check_output(["pactl", "list", "sink-inputs"], env=ENV, text=True, timeout=3)
        return "Corked: no" in out
    except Exception:
        return False

def get_state():
    try:
        return json.loads(U.urlopen("http://localhost:8080/data/state", timeout=3).read().decode())
    except Exception:
        return {}

def main():
    # Disable Xorg's own uncoordinated blanking; we manage DPMS explicitly
    subprocess.call(["xset", "s", "off"], env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    subprocess.call(["xset", "+dpms", "dpms", "0", "0", "0"], env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    in_sleep = False
    in_saver = False
    while True:
        time.sleep(5)
        idle = get_idle_sec()
        if idle < 10:
            if in_sleep:
                subprocess.call(["xset", "dpms", "force", "on"], env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                in_sleep = False
            in_saver = False
            continue
        if is_playing_audio():
            in_saver = False
            continue
        if idle >= SLEEP_SEC:
            if not in_sleep:
                subprocess.call(["xset", "dpms", "force", "off"], env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                in_sleep = True
        elif idle >= SAVER_SEC:
            if not in_saver:
                st = get_state()
                if not st.get("kodi") and "/saver" not in (st.get("url") or ""):
                    try: U.urlopen("http://localhost:8080/c/saver", timeout=3).read()
                    except Exception: pass
                in_saver = True

if __name__ == "__main__":
    main()
