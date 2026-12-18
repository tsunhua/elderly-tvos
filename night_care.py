#!/usr/bin/env python3
"""Night-time automatic volume & brightness limiter (runs every 30 min via cron).
21:00-21:59 -> max brightness 0.80, max volume 45%
22:00-22:59 -> max brightness 0.65, max volume 35%
23:00-06:59 -> max brightness 0.50, max volume 25%
07:00-20:59 -> restore brightness to 1.00 and volume to at least 70% (once on transition from night)
"""
import os, re, sys, time, subprocess

ENV = dict(os.environ)
ENV["DISPLAY"] = ":0"
ENV.setdefault("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")
STATE = os.path.expanduser("~/.night_state")

def get_output():
    out = subprocess.check_output(["xrandr", "--query"], env=ENV, text=True, timeout=5)
    for line in out.splitlines():
        if " connected" in line:
            return line.split()[0]
    return ""

def get_brightness():
    out = subprocess.check_output(["xrandr", "--verbose"], env=ENV, text=True, timeout=5)
    m = re.search(r"Brightness:\s*([0-9.]+)", out)
    return float(m.group(1)) if m else 1.0

def get_volume():
    out = subprocess.check_output(["pactl", "get-sink-volume", "@DEFAULT_SINK@"], env=ENV, text=True, timeout=5)
    vals = [int(x) for x in re.findall(r"(\d+)%", out)]
    return max(vals) if vals else 0

def target_for(hour):
    if hour == 21: return 0.80, 45
    if hour == 22: return 0.65, 35
    if hour >= 23 or hour < 7: return 0.50, 25
    return None

def main():
    dry = "--test" in sys.argv
    now = time.localtime()
    hr = now.tm_hour
    ts = time.strftime("%Y-%m-%d %H:%M:%S", now)
    disp = get_output()
    cur_b = get_brightness()
    cur_v = get_volume()
    tgt = target_for(hr)

    if dry:
        print(f"[{ts}] TEST disp={disp} cur_b={cur_b:.2f} cur_v={cur_v}% target={tgt}")
        return

    if tgt is not None:
        max_b, max_v = tgt
        changed = []
        if disp and cur_b > max_b + 0.01:
            subprocess.call(["xrandr", "--output", disp, "--brightness", f"{max_b:.2f}"], env=ENV)
            changed.append(f"brightness {cur_b:.2f}->{max_b:.2f}")
        if cur_v > max_v:
            subprocess.call(["pactl", "set-sink-volume", "@DEFAULT_SINK@", f"{max_v}%"], env=ENV)
            changed.append(f"volume {cur_v}%->{max_v}%")
        open(STATE, "w").write("night")
        if changed:
            print(f"[{ts}] NIGHT ({hr:02d}h): " + ", ".join(changed))
    else:
        was = open(STATE).read().strip() if os.path.exists(STATE) else ""
        if was == "night":
            changed = []
            if disp and cur_b < 0.99:
                subprocess.call(["xrandr", "--output", disp, "--brightness", "1.00"], env=ENV)
                changed.append(f"brightness {cur_b:.2f}->1.00")
            if cur_v < 70:
                subprocess.call(["pactl", "set-sink-volume", "@DEFAULT_SINK@", "70%"], env=ENV)
                changed.append(f"volume {cur_v}%->70%")
            if changed:
                print(f"[{ts}] DAY ({hr:02d}h): restored " + ", ".join(changed))
        if was != "day":
            open(STATE, "w").write("day")

if __name__ == "__main__":
    main()
