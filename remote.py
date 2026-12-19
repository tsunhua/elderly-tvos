#!/usr/bin/env python3
"""TV box web server on :8080 (home LAN only, no auth).
  /          card launcher          /live       live TV page
  /remote    phone remote           /p?u=URL    HLS proxy (public hosts only)
  /c/<cmd>   run a remote command   /data/*     channels.json, epg.json"""
import os, re, ssl, json, shlex, time, socket, ipaddress, subprocess, urllib.request, urllib.parse, http.cookiejar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
BASE = os.environ.get("TVBASE", os.path.expanduser("~"))
ENV = dict(os.environ, DISPLAY=":0")
FOCUS = "xdotool windowfocus $(xdotool search --onlyvisible --class tvmain | head -1) 2>/dev/null; sleep 0.15; "
KODI_QUIT = "pid=$(pgrep -x kodi.bin | head -1); [ -n \"$pid\" ] && { python3 /home/tv/kodi_send.py 'Quit()'; sleep 1.5; kill -0 $pid 2>/dev/null && kill $pid; sleep 1; kill -0 $pid 2>/dev/null && kill -9 $pid; }"
def kodi_up(): return subprocess.call(["pgrep", "-x", "kodi.bin"], stdout=subprocess.DEVNULL) == 0
def is_muted():
    try: return "yes" in subprocess.check_output(["pactl", "get-sink-mute", "@DEFAULT_SINK@"], env=ENV, text=True, timeout=2).lower()
    except Exception: return False
def sh(c):
    if c.startswith("xdotool"):
        if kodi_up():  # Kodi is open: focus its window and send the key there
            if c == "xdotool key alt+Left": c = "xdotool key BackSpace"
            c = "xdotool windowfocus $(xdotool search --onlyvisible --class Kodi | head -1) 2>/dev/null; sleep 0.1; " + c
            return subprocess.Popen(c, shell=True, env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        c = FOCUS + c
    subprocess.Popen(c, shell=True, env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
NAVS = {"home": "http://localhost:8080/", "live": "http://localhost:8080/live",
        "bili": "http://localhost:8080/bili", "saver": "http://localhost:8080/saver",
        "movie": "http://localhost:8080/movie", "opera": "http://localhost:8080/opera",
        "wifi": "http://localhost:8080/wifi", "ddys": "https://ddys.app/",
        "game": "https://play.chocobox.app/",
        "iqiyi": "https://www.iqiyi.com/", "qq": "https://v.qq.com/", "youku": "https://www.youku.com/",
        "mgtv": "https://www.mgtv.com/"}
STATE = {"url": ""}; PENDING = {}
BARFILE = os.path.join(BASE, ".barstate")
def bar_state():
    try: return open(BARFILE).read().strip() or "open"
    except OSError: return "open"
def lan_ip():
    import socket
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("223.5.5.5", 53)); ip = s.getsockname()[0]; s.close(); return ip
    except OSError: return ""
CMDS = {
 "vol_up": "sh -c 'v=$(pactl get-sink-volume @DEFAULT_SINK@ | grep -oE \"[0-9]+%\" | head -1 | tr -d %); [ \"${v:-0}\" -lt 100 ] && pactl set-sink-volume @DEFAULT_SINK@ +5%'",
 "vol_down": "pactl set-sink-volume @DEFAULT_SINK@ -5%",
 "mute": "pactl set-sink-mute @DEFAULT_SINK@ toggle",
 "kodi": "pgrep -x kodi.bin >/dev/null || LD_LIBRARY_PATH=/home/tv/.kodi/lib kodi --standalone",
 "key_f": "xdotool key f", "key_d": "xdotool key d", "key_j": "xdotool key j", "key_l": "xdotool key l",
 "pgup": "xdotool key Prior", "pgdn": "xdotool key Next", "reload": "xdotool key F5",
 "close": "python3 /home/tv/kodi_send.py 'Quit()'; sleep 4; pkill -x kodi.bin; sleep 3; pkill -9 -x kodi.bin",
 "zoom_in": "xdotool key ctrl+plus", "zoom_out": "xdotool key ctrl+minus", "zoom_reset": "xdotool key ctrl+0",
 "space": "xdotool key space", "left": "xdotool key Left", "right": "xdotool key Right",
 "up": "xdotool key Up", "down": "xdotool key Down", "enter": "xdotool key Return", "back": "xdotool key alt+Left",
 "reboot": "sudo reboot", "off": "sudo poweroff",
}
BTN = [("vol_down","音量-",0),("mute","靜音",0),("vol_up","音量+",1),
 ("up","↑",1),("left","←",0),("enter","OK",0),("right","→",1),("down","↓",1),
 ("home","主頁",0),("back","返回",0),("space","播放/暫停",1),
 ("live","電視直播",0),("kodi","Kodi",0),("bili","B站",0),("iqiyi","愛奇藝",1),
 ("zoom_in","字體＋",0),("zoom_out","字體－",1),("close","關閉Kodi",0),("reboot","重開機",0),("off","關機",0)]
REMOTE = "<meta name=viewport content='width=device-width'><style>button,input{font-size:22px;margin:6px;padding:14px 18px}</style><input id=t placeholder='在这里打字，送到电视' style='width:70%'><button onclick=\"fetch('/type?t='+encodeURIComponent(t.value));t.value=''\">送出</button><br>" + "".join(
 f"<button onclick=\"fetch('/c/{k}')\">{l}</button>" + ("<br>" if br else "") for k, l, br in BTN)
UA = "Mozilla/5.0"
def public_host(host):
    try:
        for a in socket.getaddrinfo(host, None):
            ip = ipaddress.ip_address(a[4][0])
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_multicast or ip.is_reserved: return False
        return True
    except Exception: return False
def prox(u, ref=""): return "/p?u=" + urllib.parse.quote(u, safe="") + ("&r=" + urllib.parse.quote(ref, safe="") if ref else "")
def rewrite(text, base, ref=""):
    out = []
    for l in text.splitlines():
        s = l.strip()
        if not s: out.append(l)
        elif s.startswith("#"):
            out.append(re.sub(r'URI="([^"]+)"', lambda m: 'URI="%s"' % prox(urllib.parse.urljoin(base, m.group(1)), ref), l))
        else: out.append(prox(urllib.parse.urljoin(base, s), ref))
    return "\n".join(out) + "\n"
STATIC = {"/": ("launcher.html", "text/html; charset=utf-8"), "/more": ("more.html", "text/html; charset=utf-8"),
          "/bili": ("bili.html", "text/html; charset=utf-8"), "/wifi": ("wifi.html", "text/html; charset=utf-8"),
          "/saver": ("saver.html", "text/html; charset=utf-8"),
          "/movie": ("media.html", "text/html; charset=utf-8"), "/opera": ("media.html", "text/html; charset=utf-8"),
          "/bar": ("bar.html", "text/html; charset=utf-8"), "/live": ("live.html", "text/html; charset=utf-8"),
          "/hls.min.js": ("hls.min.js", "application/javascript"),
          "/qrcode.js": ("qrcode.min.js", "application/javascript"),
          "/data/channels.json": ("live/channels.json", "application/json; charset=utf-8"),
          "/data/epg.json": ("live/epg.json", "application/json; charset=utf-8")}
MEDIA_DIRS = {"movie": "/media/movie", "opera": "/media/opera"}
VID_EXTS = {".mp4", ".mkv", ".flv", ".avi", ".mov", ".webm", ".m4v", ".ts"}
def clean_title(kind, fn):
    stem = os.path.splitext(fn)[0]
    if kind == "movie":
        if stem.startswith("Pulp Fiction"): return "低俗小说", "1994"
        yr = ""
        m = re.search(r"\b(19\d\d|20\d\d)\b", stem)
        if m: yr = m.group(1)
        s = re.sub(r"^No\.\d+_?", "", stem)
        s = re.sub(r"\s*\(?(19\d\d|20\d\d)\)?.*$", "", s)
        s = re.sub(r"[\.\s]+[A-Za-z].*$", "", s)
        s = re.sub(r"\s*(1080p|2160p|720p|蓝光版).*$", "", s, flags=re.I).strip(" ._")
        return (s or stem), yr
    s = re.sub(r"\.(x264|aac|h264|mp4|flv)\b", "", stem, flags=re.I)
    s = re.sub(r"(_?batch|_?标清|_?高清)$", "", s, flags=re.I)
    s = re.sub(r"^\d+[\.\-_]?\s*(潮剧)?\s*", "", s)
    m = re.match(r"^《([^》]+)》\s*[_\-\s]*(.*)$", s)
    if m:
        t = m.group(1).strip()
        sub = re.sub(r"^[_\-\s]+|[_\-\s]+$", "", m.group(2))
        sub = re.sub(r"(_?标清|_?batch)$", "", sub).strip(" _-")
        return t, sub
    return s.strip(" _-") or stem, ""
def list_media(kind):
    d = MEDIA_DIRS.get(kind)
    if not d or not os.path.isdir(d): return []
    all_files = set(os.listdir(d))
    out = []
    for fn in sorted(all_files):
        ext = os.path.splitext(fn)[1].lower()
        if ext not in VID_EXTS: continue
        stem = os.path.splitext(fn)[0]
        poster = ""
        for pext in (".jpg", ".jpeg", ".png"):
            pf = stem + "-poster" + pext
            if pf in all_files:
                poster = f"/media/{kind}/" + urllib.parse.quote(pf); break
        title, sub = clean_title(kind, fn)
        out.append({"title": title, "sub": sub, "file": fn, "poster": poster, "native": ext in (".mp4", ".webm", ".m4v")})
    return out
BILI_H = {"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36", "Referer": "https://www.bilibili.com/"}
BILI_OP = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
BILI_INIT = [0.0]
def bili_get(url):
    if time.time() - BILI_INIT[0] > 1800:
        try: BILI_OP.open(urllib.request.Request("https://www.bilibili.com/", headers=BILI_H), timeout=6).read(200); BILI_INIT[0] = time.time()
        except Exception: pass
    return json.loads(BILI_OP.open(urllib.request.Request(url, headers=BILI_H), timeout=8).read().decode("utf-8", "ignore"))
BILI_BAD = re.compile(r"整形|整容|丰胸|乳头|胸部|性感|黑丝|白丝|丝袜|擦边|内衣|比基尼|泳装|大尺度|福利姬|诱惑|色情|情色|出轨|约炮|恐怖|鬼片|惊悚|灵异|血腥|暴力|凶杀|死了|自杀|低俗|asmr|娇喘", re.I)
def bili_list(cat, q="", page=1):
    KW = {
        "news": "时事 新闻 国际 深度 解读",
        "opera": "潮剧 戏曲 精选",
        "movie": "经典电影 完整版 高清",
        "drama": "经典电视剧 全集 国产剧",
        "doc": "央视 纪录片 自然 历史",
        "kids": "少儿 动画片 故事 绘本",
        "food": "家常菜 美食 做法",
        "music": "经典老歌 怀旧 金曲",
        "sci": "科普 动物 自然 世界",
        "health": "中老年 养生 八段锦 太极",
        "journal": "手帐 拼贴 手账 排版",
    }
    kw = q or KW.get(cat, KW["doc"])
    d = bili_get(f"https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword={urllib.parse.quote(kw)}&page={page}")
    raw = (d.get("data") or {}).get("result") or []
    out = []
    for it in raw:
        bv = it.get("bvid") or ""
        if not bv: continue
        t = re.sub(r"<[^>]+>", "", it.get("title") or "").replace("&amp;", "&").replace("&quot;", '"').replace("&lt;", "<").replace("&gt;", ">")
        if BILI_BAD.search(t): continue
        pic = it.get("pic") or ""
        if pic.startswith("//"): pic = "https:" + pic
        elif pic.startswith("http://"): pic = "https://" + pic[7:]
        dur = it.get("duration") or ""
        if isinstance(dur, int):
            m, s = divmod(dur, 60); h, m = divmod(m, 60)
            dur = f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"
        author = (it.get("owner") or {}).get("name") or it.get("author") or ""
        out.append({"bvid": bv, "cid": it.get("cid") or 0, "title": t, "pic": pic, "dur": str(dur), "author": author})
        if len(out) >= 24: break
    return out
def bili_play(bvid, cid=0):
    if not cid:
        v = bili_get(f"https://api.bilibili.com/x/web-interface/view?bvid={urllib.parse.quote(bvid)}")
        cid = (v.get("data") or {}).get("cid") or 0
    if not cid: return ""
    p = bili_get(f"https://api.bilibili.com/x/player/playurl?bvid={urllib.parse.quote(bvid)}&cid={cid}&qn=64&fnval=1&platform=html5&high_quality=1")
    durl = (p.get("data") or {}).get("durl") or []
    return durl[0].get("url", "") if durl else ""
def saved_wifi_map(env):
    m = {}
    try:
        out = subprocess.check_output(["nmcli", "-t", "-f", "NAME,TYPE", "con", "show"], env=env, text=True, timeout=5)
        for line in out.splitlines():
            parts = line.split(":")
            if len(parts) >= 2 and parts[-1] == "802-11-wireless":
                cname = ":".join(parts[:-1])
                try:
                    ssid = subprocess.check_output(["nmcli", "-g", "802-11-wireless.ssid", "con", "show", cname], env=env, text=True, timeout=3).strip()
                    if ssid: m[ssid] = cname
                except Exception: pass
    except Exception: pass
    return m

def wifi_status(rescan=False):
    env = dict(ENV, LC_ALL="C.UTF-8")
    if rescan:
        for cmd in (["sudo", "-n", "nmcli", "dev", "wifi", "rescan"], ["nmcli", "dev", "wifi", "rescan"]):
            try:
                if subprocess.call(cmd, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5) == 0:
                    time.sleep(1.5); break
            except Exception: pass
    saved = saved_wifi_map(env)
    nets, cur_ssid, cur_sig = [], "", 0
    seen = set()
    try:
        out = subprocess.check_output(["nmcli", "-t", "-f", "ACTIVE,SSID,SIGNAL,SECURITY", "dev", "wifi", "list"], env=env, text=True, timeout=5)
        for line in out.splitlines():
            parts = line.split(":")
            if len(parts) < 4: continue
            act, ssid, sig, sec = parts[0] == "yes", ":".join(parts[1:-2]).strip(), int(parts[-2] or 0), parts[-1]
            if not ssid: continue
            if act: cur_ssid, cur_sig = ssid, sig
            if ssid not in seen:
                seen.add(ssid)
                nets.append({"active": act, "ssid": ssid, "signal": sig, "sec": sec, "saved": ssid in saved})
    except Exception: pass
    nets.sort(key=lambda x: (not x["active"], not x["saved"], -x["signal"]))
    return {"connected": bool(cur_ssid), "ssid": cur_ssid, "signal": cur_sig, "ip": lan_ip(), "networks": nets[:20]}

def wifi_connect(ssid, pwd=""):
    env = dict(ENV, LC_ALL="C.UTF-8")
    saved = saved_wifi_map(env)
    if not pwd and ssid in saved:
        cname = saved[ssid]
        subprocess.call(["sudo", "-n", "nmcli", "dev", "wifi", "rescan"], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
        r = subprocess.run(["sudo", "-n", "nmcli", "con", "up", cname], env=env, capture_output=True, text=True, timeout=25)
        if r.returncode == 0: return True, "已切换并连接成功"
        return False, (r.stderr or r.stdout or "").strip() or "切换失败，请重新输入密码"
    subprocess.call(["sudo", "-n", "nmcli", "dev", "wifi", "rescan"], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=6)
    time.sleep(1.5)
    subprocess.call(["sudo", "-n", "nmcli", "con", "delete", ssid], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
    add_cmd = ["sudo", "-n", "nmcli", "con", "add", "type", "wifi", "con-name", ssid, "ifname", "*", "ssid", ssid, "connection.autoconnect", "yes", "connection.autoconnect-priority", "20"]
    if pwd:
        add_cmd += ["wifi-sec.key-mgmt", "wpa-psk", "wifi-sec.psk", pwd]
    r1 = subprocess.run(add_cmd, env=env, capture_output=True, text=True, timeout=10)
    if r1.returncode != 0:
        err = (r1.stderr or r1.stdout or "").strip()
        return False, err or "创建 Wi-Fi 配置失败"
    r2 = subprocess.run(["sudo", "-n", "nmcli", "con", "up", ssid], env=env, capture_output=True, text=True, timeout=25)
    if r2.returncode == 0:
        return True, "连接成功"
    err = (r2.stderr or r2.stdout or "").strip()
    return False, err or "连接失败，请检查密码是否正确"

WP_CACHE = [0.0, []]
def get_wallpapers():
    wdir = os.path.join(BASE, "wallpapers")
    local = []
    if os.path.isdir(wdir):
        for fn in sorted(os.listdir(wdir)):
            if os.path.splitext(fn)[1].lower() in (".jpg", ".jpeg", ".png", ".webp"):
                local.append("/wallpapers/" + urllib.parse.quote(fn))
    if local: return local
    if time.time() - WP_CACHE[0] < 3600 and WP_CACHE[1]: return WP_CACHE[1]
    urls = []
    for idx in (0, 8):
        try:
            d = json.loads(urllib.request.urlopen(urllib.request.Request(
                f"https://cn.bing.com/HPImageArchive.aspx?format=js&idx={idx}&n=8&mkt=zh-CN",
                headers={"User-Agent": UA}), timeout=6).read().decode("utf-8", "ignore"))
            for im in d.get("images") or []:
                u = im.get("url") or ""
                if u: urls.append("https://cn.bing.com" + u if u.startswith("/") else u)
        except Exception: pass
    if urls: WP_CACHE[0], WP_CACHE[1] = time.time(), list(dict.fromkeys(urls))
    return WP_CACHE[1]

class H(BaseHTTPRequestHandler):
    def reply(self, code, body=b"", ctype="text/plain", extra=None):
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items(): self.send_header(k, v)
        self.end_headers(); self.wfile.write(body)
    def do_GET(self):
        u = urllib.parse.urlparse(self.path); p = u.path
        if p.startswith("/c/") and p != "/c/saver":
            subprocess.Popen(["xset", "dpms", "force", "on"], env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if p == "/c/mute":
            subprocess.call(["pactl", "set-sink-mute", "@DEFAULT_SINK@", "toggle"], env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return self.reply(200, json.dumps({"muted": is_muted()}).encode(), "application/json", {"Cache-Control": "no-store"})
        if p == "/c/bar_toggle":
            new = "closed" if bar_state() == "open" else "open"; open(BARFILE, "w").write(new); sh("sh /home/tv/layout.sh"); return self.reply(204)
        if p == "/c/push":
            target = urllib.parse.parse_qs(u.query).get("u", [""])[0]
            if not target.startswith("/"): return self.reply(400, b"bad")
            if kodi_up(): subprocess.Popen(KODI_QUIT, shell=True)
            PENDING["nav"] = "http://localhost:8080" + target
            return self.reply(204)
        if p == "/c/play":
            q = urllib.parse.parse_qs(u.query)
            kind = q.get("t", [""])[0]; fn = os.path.basename(q.get("f", [""])[0])
            d = MEDIA_DIRS.get(kind)
            if not d or not fn: return self.reply(400, b"bad")
            fp = os.path.join(d, fn)
            if not os.path.isfile(fp): return self.reply(404, b"not found")
            sh("sh /home/tv/play_kodi.sh " + shlex.quote(fp))
            return self.reply(204)
        if p.startswith("/wallpapers/"):
            fn = os.path.basename(urllib.parse.unquote(p[len("/wallpapers/"):]))
            fp = os.path.join(BASE, "wallpapers", fn)
            if not os.path.isfile(fp): return self.reply(404, b"not found")
            return self.reply(200, open(fp, "rb").read(), "image/jpeg", {"Cache-Control": "max-age=86400"})
        if p == "/api/wallpapers":
            return self.reply(200, json.dumps(get_wallpapers()).encode(), "application/json", {"Cache-Control": "no-store"})
        if p == "/api/wifi/status":
            rescan = urllib.parse.parse_qs(u.query).get("rescan", ["0"])[0] == "1"
            return self.reply(200, json.dumps(wifi_status(rescan), ensure_ascii=False).encode(), "application/json; charset=utf-8", {"Cache-Control": "no-store"})
        if p == "/api/wifi/connect":
            q = urllib.parse.parse_qs(u.query)
            ssid = q.get("ssid", [""])[0].strip(); pwd = q.get("pwd", [""])[0]
            if not ssid: return self.reply(400, json.dumps({"ok": False, "msg": "请输入 Wi-Fi 名称"}).encode(), "application/json; charset=utf-8")
            ok, msg = wifi_connect(ssid, pwd)
            return self.reply(200, json.dumps({"ok": ok, "msg": msg}, ensure_ascii=False).encode(), "application/json; charset=utf-8", {"Cache-Control": "no-store"})
        if p == "/api/bili/list":
            q = urllib.parse.parse_qs(u.query)
            try: items = bili_list(q.get("cat", ["popular"])[0], q.get("q", [""])[0].strip(), int(q.get("p", ["1"])[0]))
            except Exception: items = []
            return self.reply(200, json.dumps(items, ensure_ascii=False).encode(), "application/json; charset=utf-8", {"Cache-Control": "no-store"})
        if p == "/api/bili/play":
            q = urllib.parse.parse_qs(u.query)
            bv = q.get("bvid", [""])[0].strip()
            try: cid = int(q.get("cid", ["0"])[0])
            except ValueError: cid = 0
            try: raw_u = bili_play(bv, cid)
            except Exception: raw_u = ""
            if not raw_u: return self.reply(404, b'{"url":""}', "application/json")
            return self.reply(200, json.dumps({"url": prox(raw_u, "https://www.bilibili.com/")}).encode(), "application/json", {"Cache-Control": "no-store"})
        if p == "/api/media":
            kind = urllib.parse.parse_qs(u.query).get("t", ["movie"])[0]
            return self.reply(200, json.dumps(list_media(kind), ensure_ascii=False).encode(), "application/json; charset=utf-8", {"Cache-Control": "no-store"})
        if p.startswith("/media/"):
            parts = p.split("/", 3)
            if len(parts) != 4 or parts[2] not in MEDIA_DIRS: return self.reply(404, b"not found")
            fn = os.path.basename(urllib.parse.unquote(parts[3]))
            fp = os.path.join(MEDIA_DIRS[parts[2]], fn)
            if not os.path.isfile(fp): return self.reply(404, b"not found")
            ext = os.path.splitext(fn)[1].lower()
            ct = {".mp4": "video/mp4", ".webm": "video/webm", ".m4v": "video/mp4", ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png"}.get(ext, "application/octet-stream")
            sz = os.path.getsize(fp)
            rng = self.headers.get("Range")
            if rng and rng.startswith("bytes="):
                m = re.match(r"bytes=(\d*)-(\d*)", rng)
                if m:
                    start = int(m.group(1)) if m.group(1) else 0
                    end = int(m.group(2)) if m.group(2) else sz - 1
                    end = min(end, sz - 1)
                    if start > end or start >= sz: return self.reply(416, b"")
                    length = end - start + 1
                    self.send_response(206); self.send_header("Content-Type", ct); self.send_header("Accept-Ranges", "bytes")
                    self.send_header("Content-Range", f"bytes {start}-{end}/{sz}"); self.send_header("Content-Length", str(length))
                    self.end_headers()
                    with open(fp, "rb") as f:
                        f.seek(start); rem = length
                        while rem > 0:
                            buf = f.read(min(262144, rem))
                            if not buf: break
                            try: self.wfile.write(buf)
                            except BrokenPipeError: break
                            rem -= len(buf)
                    return
            self.send_response(200); self.send_header("Content-Type", ct); self.send_header("Accept-Ranges", "bytes"); self.send_header("Content-Length", str(sz))
            self.end_headers()
            with open(fp, "rb") as f:
                while True:
                    buf = f.read(262144)
                    if not buf: break
                    try: self.wfile.write(buf)
                    except BrokenPipeError: break
            return
        if p.startswith("/c/") and p[3:] in NAVS and kodi_up(): subprocess.Popen(KODI_QUIT, shell=True)
        if p.startswith("/c/") and p[3:] in NAVS: PENDING["nav"] = NAVS[p[3:]]; return self.reply(204)
        if p.startswith("/c/") and p[3:] in CMDS: sh(CMDS[p[3:]]); return self.reply(204)
        if p == "/poll":
            q = urllib.parse.parse_qs(u.query)
            STATE["polls"] = STATE.get("polls", 0) + 1
            if q.get("u"): STATE["url"] = q["u"][0][:300]
            out = dict(PENDING); PENDING.clear()
            return self.reply(200, json.dumps(out).encode(), "application/json", {"Cache-Control": "no-store"})
        if p == "/data/state": return self.reply(200, json.dumps(dict(STATE, bar=bar_state(), ip=lan_ip(), kodi=kodi_up(), muted=is_muted())).encode(), "application/json", {"Cache-Control": "no-store"})
        if p == "/m":  # touchpad: move / click / scroll
            q = urllib.parse.parse_qs(u.query); g = lambda k: q.get(k, ["0"])[0]
            try: dx, dy, s = int(float(g("dx"))), int(float(g("dy"))), int(g("s"))
            except ValueError: return self.reply(400, b"bad")
            dx, dy, s = max(-400, min(400, dx)), max(-400, min(400, dy)), max(-10, min(10, s))
            b = g("b")
            if dx or dy: cmd = "xdotool mousemove_relative -- %d %d" % (dx, dy)
            elif s: cmd = "xdotool click --repeat %d %d" % (abs(s), 4 if s < 0 else 5)
            elif b in ("1", "3"): cmd = "xdotool click " + b
            else: return self.reply(204)
            subprocess.Popen(cmd, shell=True, env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return self.reply(204)
        if p == "/type":
            t = urllib.parse.parse_qs(u.query).get("t", [""])[0][:200]
            if t: subprocess.Popen(FOCUS + "xdotool type --delay 20 -- " + shlex.quote(t), shell=True, env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return self.reply(204)
        if p == "/remote": return self.reply(200, open(os.path.join(BASE, "remote.html"), "rb").read(), "text/html; charset=utf-8", {"Cache-Control": "no-cache"})
        if p == "/log":
            with open(os.path.join(BASE, "live", "client.log"), "a") as f: f.write(urllib.parse.parse_qs(u.query).get("m", [""])[0][:500] + "\n")
            return self.reply(204)
        if p == "/p": q = urllib.parse.parse_qs(u.query); return self.proxy(q.get("u", [""])[0], q.get("r", [""])[0])
        if p in STATIC:
            f, ct = STATIC[p]
            try: body = open(os.path.join(BASE, f), "rb").read()
            except OSError: return self.reply(404, b"not found")
            return self.reply(200, body, ct, {"Cache-Control": "no-cache"})
        self.reply(404, b"not found")
    def proxy(self, url, ref=""):
        pu = urllib.parse.urlparse(url)
        if pu.scheme not in ("http", "https") or not pu.hostname or not public_host(pu.hostname): return self.reply(403, b"blocked")
        try:
            hdrs = {"User-Agent": UA}
            if ref: hdrs["Referer"] = ref
            rng = self.headers.get("Range")
            if rng: hdrs["Range"] = rng
            for attempt in (1, 2):
                try:
                    r = urllib.request.urlopen(urllib.request.Request(url, headers=hdrs), timeout=12)
                    head = r.read(8); break
                except Exception as e:
                    if attempt == 2: raise
                    time.sleep(0.5)
            if head.startswith(b"#EXTM3U"):
                text = (head + r.read(4_000_000)).decode("utf-8", "ignore")
                return self.reply(200, rewrite(text, r.geturl(), ref).encode(), "application/vnd.apple.mpegurl", {"Cache-Control": "no-cache"})
            self.send_response(getattr(r, "status", 200))
            self.send_header("Content-Type", r.headers.get("Content-Type") or "video/mp2t")
            for hk in ("Content-Length", "Content-Range", "Accept-Ranges"):
                if r.headers.get(hk): self.send_header(hk, r.headers.get(hk))
            self.end_headers(); self.wfile.write(head)
            while True:
                b = r.read(65536)
                if not b: break
                try: self.wfile.write(b)
                except BrokenPipeError: break
        except Exception as e:
            try:
                with open(os.path.join(BASE, "live", "client.log"), "a") as f: f.write("proxy err %s: %r\n" % (url[:90], e))
            except Exception: pass
            try: self.reply(502, b"upstream error")
            except Exception: pass
    def log_message(self, *a): pass
if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8080), H).serve_forever()
