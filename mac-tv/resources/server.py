#!/usr/bin/env python3
"""酷玩 TV (macOS) local backend server on :18080.
Provides:
  /                     Mac TV minimalist UI (tv.html)
  /remote               Mobile phone neumorphic remote UI (remote.html)
  /api/events           Server-Sent Events stream pushing phone commands to Mac UI
  /c/<cmd>              Remote commands (navigation, playback, macOS volume/mute)
  /api/mouse            Touchpad cursor move / click / two-finger scroll
  /api/volume           Get/set macOS system volume (0..100) via osascript
  /api/state            Current Mac TV state + volume + LAN IP
  /api/config           Live sources, channels, Bilibili categories, custom videos
  /api/live/*           Live TV sources, custom channels, segment-level probe refresh, play
  /api/dduan/*          DduanYs domain health probe, cached list/pagination, search, sources, play
  /api/bili/*           Bilibili search, categories, playurl, push to Mac
  /api/video/*          Custom video bookmarks (BV / direct URL)
  /p?u=...&r=...        HLS / MP4 / Image proxy (adds Referer/UA for Bilibili, DduanYs, IPTV)
"""
import os
import re
import ssl
import sys
import json
import time
import uuid
import queue
import socket
import threading
import subprocess
import urllib.parse
import urllib.request
import http.cookiejar
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

RES_DIR = os.path.dirname(os.path.abspath(__file__))
DATA_DIR = os.path.expanduser("~/Library/Application Support/KuwanTV")
os.makedirs(DATA_DIR, exist_ok=True)
CONFIG_FILE = os.path.join(DATA_DIR, "config.json")
CHANNELS_FILE = os.path.join(DATA_DIR, "channels_cache.json")

PORT = int(os.environ.get("KUWAN_PORT", "18080"))
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
SSL_CTX = ssl._create_unverified_context()

GH_PROXY = "https://gh-proxy.com/https://raw.githubusercontent.com/"
IPTV_ORG = "https://iptv-org.github.io/iptv/"

# ---------- Event Bus (SSE) ----------
SSE_CLIENTS = set()
SSE_LOCK = threading.Lock()
TV_STATE = {"screen": "home", "title": "主頁"}


def broadcast(event_type, payload=None):
    msg = json.dumps({"type": event_type, "data": payload or {}}, ensure_ascii=False)
    with SSE_LOCK:
        dead = []
        for q in SSE_CLIENTS:
            try:
                q.put_nowait(msg)
            except Exception:
                dead.append(q)
        for q in dead:
            SSE_CLIENTS.discard(q)


# ---------- LAN & macOS Volume ----------
def lan_ip():
    for iface in ("en0", "en1", "en2", "en3"):
        try:
            ip = subprocess.check_output(["ipconfig", "getifaddr", iface], text=True, timeout=1).strip()
            if ip and not ip.startswith("198.18.") and not ip.startswith("127."):
                return ip
        except Exception:
            pass
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("223.5.5.5", 53))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def get_mac_volume():
    try:
        out = subprocess.check_output(
            ["osascript", "-e", "output volume of (get volume settings) & \",\" & output muted of (get volume settings)"],
            text=True, timeout=2
        ).strip()
        parts = [p.strip() for p in out.split(",")]
        vol = int(parts[0]) if parts and parts[0].isdigit() else 50
        muted = len(parts) > 1 and parts[1].lower() == "true"
        return vol, muted
    except Exception:
        return 50, False


def set_mac_volume(pct):
    pct = max(0, min(100, int(pct)))
    subprocess.Popen(["osascript", "-e", f"set volume output volume {pct}"],
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return pct


def toggle_mac_mute():
    _, muted = get_mac_volume()
    nv = "false" if muted else "true"
    subprocess.Popen(["osascript", "-e", f"set volume output muted {nv}"],
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return not muted


# ---------- Config Store & IPTV ----------
DEFAULT_BILI_CATS = [
    {"id": "hot", "name": "🔥 熱門精選", "keyword": "热门 精选 高能 必看"},
    {"id": "politics", "name": "🏛️ 時事政治", "keyword": "时事 政治 国际 深度 解读"},
    {"id": "books", "name": "📚 讀書聽書", "keyword": "读书 听书 讲书 好书推荐 播客"},
    {"id": "usmovie", "name": "🎬 歐美電影", "keyword": "欧美电影 高分电影 影评 解说"},
    {"id": "usseries", "name": "📺 歐美劇集", "keyword": "美剧 英剧 欧美电视剧 推荐 解说"},
    {"id": "cnmovie", "name": "🎞️ 華語港片", "keyword": "港片 华语电影 香港电影 港剧 经典 影评 解说"},
    {"id": "jpkrmovie", "name": "🌸 日韓影劇", "keyword": "日剧 韩剧 日本电影 韩国电影 高分 推荐 解说"},
    {"id": "photo", "name": "📷 攝影創作", "keyword": "摄影 教学 相机评测 调色 构图"},
    {"id": "travel", "name": "✈️ 旅遊戶外", "keyword": "旅游 旅行 户外 露营 徒步 Vlog"},
    {"id": "music", "name": "🎵 音樂現場", "keyword": "音乐 MV Live 现场 华语 欧美"},
    {"id": "tech", "name": "💻 科技數碼", "keyword": "科技 数码 评测 AI 硬件"},
    {"id": "doc", "name": "🌍 紀錄探索", "keyword": "纪录片 人文 历史 宇宙 探索"},
    {"id": "anime", "name": "⚡ 動漫番劇", "keyword": "动漫 新番 高燃混剪"},
    {"id": "vlog", "name": "🍜 美食探店", "keyword": "Vlog 探店 美食 日常"},
]

DEFAULT_LIVE_SOURCES = [
    {"id": "freetv-tw", "name": "台灣精選 (Free-TV)", "url": GH_PROXY + "Free-TV/IPTV/master/playlists/playlist_taiwan.m3u8", "enabled": True},
    {"id": "iptv-tw", "name": "台灣頻道 (iptv-org)", "url": IPTV_ORG + "countries/tw.m3u", "enabled": True},
    {"id": "suxuang-tw", "name": "台灣閩南衛視 (suxuang)", "url": GH_PROXY + "suxuang/myIPTV/main/ipv4.m3u", "enabled": True},
    {"id": "guovin-cn", "name": "中文精選 (Guovin)", "url": GH_PROXY + "Guovin/iptv-api/gd/output/result.m3u", "enabled": True},
    {"id": "iptv-cn", "name": "中國大陸 (iptv-org)", "url": IPTV_ORG + "countries/cn.m3u", "enabled": True},
    {"id": "iptv-hk", "name": "香港頻道 (iptv-org)", "url": IPTV_ORG + "countries/hk.m3u", "enabled": True},
    {"id": "iptv-music", "name": "音樂頻道 (iptv-org)", "url": IPTV_ORG + "categories/music.m3u", "enabled": True},
    {"id": "iptv-news", "name": "國際新聞 (iptv-org)", "url": IPTV_ORG + "categories/news.m3u", "enabled": True},
    {"id": "iptv-us", "name": "美國頻道 (iptv-org)", "url": IPTV_ORG + "countries/us.m3u", "enabled": True},
    {"id": "iptv-uk", "name": "英國頻道 (iptv-org)", "url": IPTV_ORG + "countries/uk.m3u", "enabled": True},
    {"id": "iptv-jp", "name": "日本頻道 (iptv-org)", "url": IPTV_ORG + "countries/jp.m3u", "enabled": True},
    {"id": "iptv-kr", "name": "韓國頻道 (iptv-org)", "url": IPTV_ORG + "countries/kr.m3u", "enabled": True},
]

DEFAULT_DDUAN_DOMAINS = [
    "https://dduanys.homes",
    "https://ddys.io",
    "https://ddys.pro",
    "https://ddys.mov",
    "https://ddys.tv",
    "https://ddys.art",
    "https://ddys.site",
]

BLOCK_RE = re.compile(r"cctv|cetv|央视|央視|中央电视|中央電視|中国教育电视台|咪咕直播|cmvideo\.cn|广播|廣播|电台|電台|之声|之聲|qingting\.fm|cnr\.cn", re.I)
SHOP_RE = re.compile(r"购物|購物|shop|qvc|gstv|tvsn|ショッピング|ショップ|ジャパネット|쇼핑|홈쇼핑|home\s*mall|剁手", re.I)
BRACKET_RE = re.compile(r"\s*[\(\[「].*?[\)\]」]")
NORM_RE = re.compile(r"[\s\-_]|高清|超清|标清|標清|HD|频道|頻道", re.I)
CJK_RE = re.compile(r"[\u4e00-\u9fff]")

NAME_MAP = [
    ("guangzhou tv", "廣州綜合"), ("harbin movie", "哈爾濱影視"), ("brtv kaku", "北京卡酷少兒"),
    ("fujian children", "福建少兒"), ("tvbs-asia", "TVBS 亞洲台"), ("tvbs news", "TVBS 新聞台"),
    ("bbc world", "BBC 國際新聞"), ("bbc news", "BBC 新聞"), ("cnn", "CNN 新聞"),
    ("al jazeera", "半島電視台"), ("bloomberg", "彭博財經"), ("nhk world", "NHK 國際台"),
    ("france 24", "法蘭西24新聞"), ("dw english", "德國之聲"), ("dw news", "德國之聲新聞"),
    ("channel newsasia", "亞洲新聞台 CNA"), ("cna", "亞洲新聞台 CNA"), ("abc news", "美國 ABC 新聞"),
    ("cbs news", "美國 CBS 新聞"), ("nbc news", "美國 NBC 新聞"), ("fox news", "美國福斯新聞"),
    ("sky news", "天空新聞"), ("euronews", "歐洲新聞台"), ("arirang", "韓國阿里郎"),
    ("kbs world", "韓國 KBS 國際"), ("kbs news", "韓國 KBS 新聞"), ("ytn", "韓國 YTN 新聞"),
    ("mbc", "韓國 MBC"), ("sbs", "韓國 SBS"), ("pts", "台灣公視"), ("ftv", "台灣民視"),
    ("setn", "台灣三立新聞"), ("ebc", "台灣東森新聞"), ("daai", "台灣大愛電視"),
]

CFG_LOCK = threading.Lock()
CFG = {
    "liveSources": list(DEFAULT_LIVE_SOURCES),
    "customChannelsText": "",
    "biliCategories": list(DEFAULT_BILI_CATS),
    "customVideos": [],
    "dduanDomains": [],
    "biliCookie": "",
    "lastRefreshTime": 0,
}
CACHED_CHANNELS = []


def load_config():
    global CACHED_CHANNELS
    with CFG_LOCK:
        if os.path.exists(CONFIG_FILE):
            try:
                loaded = json.load(open(CONFIG_FILE, "r", encoding="utf-8"))
                for k in CFG:
                    if k in loaded:
                        CFG[k] = loaded[k]
                existing_cat_ids = {c.get("id") for c in (CFG.get("biliCategories") or [])}
                added_cat = False
                for dc in DEFAULT_BILI_CATS:
                    if dc["id"] not in existing_cat_ids and dc["id"] in ("politics", "books", "usmovie", "usseries", "cnmovie", "jpkrmovie", "photo", "travel"):
                        CFG["biliCategories"].insert(1, dict(dc))
                        added_cat = True
                if added_cat:
                    save_config_locked()
            except Exception:
                pass
        else:
            save_config_locked()
        if os.path.exists(CHANNELS_FILE):
            try:
                CACHED_CHANNELS = json.load(open(CHANNELS_FILE, "r", encoding="utf-8"))
            except Exception:
                CACHED_CHANNELS = []


def save_config_locked():
    tmp = CONFIG_FILE + ".tmp"
    json.dump(CFG, open(tmp, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    os.replace(tmp, CONFIG_FILE)


def save_channels_locked():
    tmp = CHANNELS_FILE + ".tmp"
    json.dump(CACHED_CHANNELS, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
    os.replace(tmp, CHANNELS_FILE)


def parse_playlist(text, default_group="自定義", is_custom=False):
    text = (text or "").strip()
    if not text:
        return []
    out = []
    if "#EXTM3U" in text.upper() or "#EXTINF" in text.upper():
        name, grp, ref = "", default_group, ""
        for raw in text.splitlines():
            l = raw.strip()
            if not l:
                continue
            if l.upper().startswith("#EXTINF"):
                gm = re.search(r'group-title="([^"]*)"', l, re.I)
                grp = (gm.group(1).strip() if gm else "") or default_group
                name = l.rsplit(",", 1)[-1].strip() if "," in l else "未命名頻道"
                ref = ""
            elif l.lower().startswith("#extvlcopt:http-referrer="):
                ref = l.split("=", 1)[1].strip()
            elif not l.startswith("#") and l.startswith(("http://", "https://")):
                out.append({"name": name or f"頻道 {len(out)+1}", "group": grp, "url": l, "referer": ref, "custom": is_custom, "backupUrls": []})
                name, ref = "", ""
    else:
        grp = default_group
        for raw in text.splitlines():
            l = raw.strip()
            if not l or l.startswith("#") or l.startswith("//") or "," not in l:
                continue
            left, right = l.split(",", 1)
            left, right = left.strip(), right.strip()
            if right.lower() == "#genre#":
                if left:
                    grp = left
                continue
            urls = [u.strip() for u in right.split("#") if u.strip().startswith(("http://", "https://"))]
            for i, u in enumerate(urls):
                n = f"{left} ({i+1})" if len(urls) > 1 else left
                out.append({"name": n, "group": grp, "url": u, "referer": "", "custom": is_custom, "backupUrls": []})
    return out


def localize_name(raw):
    clean = BRACKET_RE.sub("", raw or "").strip()
    if not clean:
        return ""
    if CJK_RE.search(clean):
        return clean
    low = clean.lower()
    for k, zh in NAME_MAP:
        if k in low:
            return zh
    return clean


def classify_group(src_id, raw_group, name):
    if src_id in ("freetv-tw", "iptv-tw"):
        return "台灣頻道"
    if src_id == "iptv-hk":
        return "香港頻道"
    if src_id == "iptv-music":
        return "音樂頻道"
    if src_id == "iptv-news":
        return "國際新聞"
    if src_id == "iptv-jp":
        return "日本頻道"
    if src_id == "iptv-kr":
        return "韓國頻道"
    if src_id in ("iptv-us", "iptv-uk"):
        g = raw_group.lower()
        if "news" in g: return "國際新聞"
        if "music" in g: return "音樂頻道"
        if "movie" in g or "cinema" in g: return "歐美電影"
        if "sport" in g: return "歐美體育"
        if "doc" in g or "science" in g: return "歐美紀錄"
        return "歐美頻道"
    s = f"{raw_group} {name}".lower()
    if any(k in s for k in ("潮州", "汕头", "汕頭", "揭阳", "揭陽", "汕尾", "潮剧", "潮劇", "闽南", "閩南", "厦门", "廈門", "泉州", "漳州", "福建", "东南卫视", "東南衛視", "海峡", "海峽")):
        return "潮汕·閩南"
    if any(k in s for k in ("台湾", "台灣", "台语", "台語", "民视", "民視", "中视", "中視", "华视", "華視", "台视", "台視", "三立", "东森", "東森", "公视", "公視", "tvbs", "中天", "年代", "非凡", "八大", "纬来", "緯來", "大爱", "大愛")):
        return "台灣頻道"
    if any(k in s for k in ("香港", "翡翠", "明珠", "凤凰", "鳳凰", "tvb", "viu", "hoy", "rthk", "港", "澳")):
        return "香港頻道"
    if any(k in s for k in ("广东", "廣東", "珠江", "南方", "广州", "廣州", "深圳")):
        return "廣東頻道"
    if any(k in s for k in ("音乐", "音樂", "mtv", "music")):
        return "音樂頻道"
    if "卫视" in s or "衛視" in s:
        return "衛視頻道"
    if any(k in s for k in ("电影", "電影", "影院", "剧场", "劇場", "movie", "cinema")):
        return "電影頻道"
    if any(k in s for k in ("体育", "體育", "sport")):
        return "體育頻道"
    if any(k in s for k in ("少儿", "少兒", "卡通", "动画", "動畫", "kids")):
        return "少兒頻道"
    return "綜合頻道"


GROUP_ORDER = {
    "台灣頻道": 0, "潮汕·閩南": 1, "香港頻道": 2, "廣東頻道": 3, "音樂頻道": 4,
    "衛視頻道": 5, "電影頻道": 6, "體育頻道": 7, "國際新聞": 8, "歐美電影": 9,
    "歐美體育": 10, "歐美紀錄": 11, "歐美頻道": 12, "日本頻道": 13, "韓國頻道": 14,
    "綜合頻道": 15, "少兒頻道": 16,
}


def is_stream_alive(url, ref="", depth=0):
    if depth > 2:
        return False
    try:
        h = {"User-Agent": UA}
        if ref:
            h["Referer"] = ref
        req = urllib.request.Request(url, headers=h)
        with urllib.request.urlopen(req, timeout=4, context=SSL_CTX) as r:
            if r.status >= 400:
                return False
            final_url = r.geturl()
            ct = (r.headers.get("Content-Type") or "").lower()
            if ct.startswith("audio/"):
                return False
            data = r.read(65536)
            if not data:
                return False
            head = data[:2048].decode("utf-8", "ignore").lstrip()
            if head.startswith("#EXTM3U"):
                text = data.decode("utf-8", "ignore")
                lines = [l.strip() for l in text.splitlines() if l.strip()]
                if "#EXT-X-STREAM-INF" in text:
                    variant = next((l for l in lines if not l.startswith("#")), "")
                    if not variant:
                        return False
                    return is_stream_alive(urllib.parse.urljoin(final_url, variant), ref, depth + 1)
                segs = [l for l in lines if not l.startswith("#")]
                if len(segs) < 2:
                    return False
                if segs[0].lower().endswith((".aac", ".mp3", ".m4a")):
                    return False
                seg_url = urllib.parse.urljoin(final_url, segs[0])
                sreq = urllib.request.Request(seg_url, headers=h)
                with urllib.request.urlopen(sreq, timeout=4, context=SSL_CTX) as sr:
                    if sr.status >= 400:
                        return False
                    if (sr.headers.get("Content-Type") or "").lower().startswith("audio/"):
                        return False
                    return len(sr.read(16384)) >= 8192
            return len(data) >= 8192 and any(k in ct for k in ("video/", "octet-stream", "flv", "mp2t"))
    except Exception:
        return False


def get_all_channels():
    with CFG_LOCK:
        custom = parse_playlist(CFG["customChannelsText"], "我的自定義", True)
        return custom + list(CACHED_CHANNELS)


REFRESH_LOCK = threading.Lock()


def refresh_channels():
    global CACHED_CHANNELS
    if not REFRESH_LOCK.acquire(blocking=False):
        return len(get_all_channels()), "正在刷新中…"
    try:
        with CFG_LOCK:
            sources = [s for s in CFG["liveSources"] if s.get("enabled") and s.get("url")]
        candidates = {}
        errors = []
        for src in sources:
            try:
                req = urllib.request.Request(src["url"], headers={"User-Agent": UA})
                body = urllib.request.urlopen(req, timeout=12, context=SSL_CTX).read().decode("utf-8", "ignore")
                items = parse_playlist(body, src["name"], False)
                added = 0
                for ch in items:
                    u = ch["url"]
                    if "[" in u:
                        continue
                    if "付费" in ch["group"] or "付費" in ch["group"] or "更新" in ch["group"]:
                        continue
                    if SHOP_RE.search(ch["name"]) or SHOP_RE.search(ch["group"]):
                        continue
                    if BLOCK_RE.search(ch["name"]) or BLOCK_RE.search(ch["group"]) or BLOCK_RE.search(u):
                        continue
                    cname = localize_name(ch["name"])
                    if not cname:
                        continue
                    grp = classify_group(src["id"], ch["group"], f"{ch['name']} {cname}")
                    if grp not in ("台灣頻道", "潮汕·閩南", "香港頻道", "廣東頻道") and ".m3u8" not in u.lower():
                        continue
                    if src["id"] in ("suxuang-tw", "guovin-cn") and grp == "綜合頻道":
                        continue
                    key = f"{grp}:{NORM_RE.sub('', cname).upper() or cname}"
                    bucket = candidates.setdefault(key, [])
                    if len(bucket) < 3 and all(x["url"] != u for x in bucket):
                        bucket.append({**ch, "name": cname, "group": grp})
                        added += 1
                    if src["id"].startswith("iptv-") and src["id"] != "iptv-tw" and added >= 90:
                        break
            except Exception as e:
                errors.append(f"{src['name']}: {e}")

        alive = []
        alive_lock = threading.Lock()

        def sort_and_cap(items):
            s = sorted(items, key=lambda c: (GROUP_ORDER.get(c["group"], 99), 0 if CJK_RE.search(c["name"]) else 1, c["name"]))
            gcnt = {}
            out = []
            for c in s:
                if GROUP_ORDER.get(c["group"], 99) >= 8 or c["group"] == "音樂頻道":
                    gcnt[c["group"]] = gcnt.get(c["group"], 0) + 1
                    if gcnt[c["group"]] > 35:
                        continue
                out.append(c)
            return out

        def check_bucket(bucket):
            global CACHED_CHANNELS
            ok = []
            for c in bucket:
                if is_stream_alive(c["url"], c.get("referer", "")):
                    ok.append(c)
                    if len(ok) >= 2:
                        break
            if not ok:
                return None
            res = dict(ok[0])
            res["backupUrls"] = [x["url"] for x in ok[1:]]
            with alive_lock:
                alive.append(res)
                # Publish incrementally so Live TV has channels within seconds on first launch
                if len(alive) in (5, 15, 35, 70, 120):
                    snap = sort_and_cap(alive)
                    with CFG_LOCK:
                        CACHED_CHANNELS = snap
                    broadcast("config_updated")
            return res

        with ThreadPoolExecutor(max_workers=32) as ex:
            list(ex.map(check_bucket, candidates.values()))

        capped = sort_and_cap(alive)

        with CFG_LOCK:
            if len(capped) >= 5 or not CACHED_CHANNELS:
                CACHED_CHANNELS = capped
                CFG["lastRefreshTime"] = int(time.time() * 1000)
                save_channels_locked()
                save_config_locked()
        broadcast("config_updated")
        total = len(get_all_channels())
        msg = f"已真流測活並載入 {total} 個可播頻道"
        return total, msg
    finally:
        REFRESH_LOCK.release()


# ---------- DduanYs API (with domain probe & 30m cache) ----------
DDUAN_ACTIVE = DEFAULT_DDUAN_DOMAINS[0]
DDUAN_LATENCY = 0
DDUAN_STATUSES = []
DDUAN_LAST_CHECK = 0
DDUAN_LIST_CACHE = {}   # path -> (ts, items)
DDUAN_DETAIL_CACHE = {} # path -> (ts, sources)


def dduan_candidates():
    with CFG_LOCK:
        custom = list(CFG.get("dduanDomains") or [])
    seen = []
    for d in custom + DEFAULT_DDUAN_DOMAINS:
        d = d.strip().rstrip("/")
        if d.startswith(("http://", "https://")) and d not in seen:
            seen.append(d)
    return seen


def dduan_refresh_domains():
    global DDUAN_ACTIVE, DDUAN_LATENCY, DDUAN_STATUSES, DDUAN_LAST_CHECK
    cands = dduan_candidates()

    def probe(dom):
        t0 = time.time()
        try:
            req = urllib.request.Request(f"{dom}/movie", headers={"User-Agent": UA})
            with urllib.request.urlopen(req, timeout=5, context=SSL_CTX) as r:
                body = r.read(65536).decode("utf-8", "ignore")
                ok = r.status == 200 and ("movie-card" in body or "低端影视" in body or "/movie/" in body)
                return {"domain": dom, "ok": ok, "ms": int((time.time() - t0) * 1000)}
        except Exception:
            return {"domain": dom, "ok": False, "ms": int((time.time() - t0) * 1000)}

    with ThreadPoolExecutor(max_workers=6) as ex:
        res = list(ex.map(probe, cands))
    res.sort(key=lambda x: (not x["ok"], x["ms"]))
    DDUAN_STATUSES = res
    DDUAN_LAST_CHECK = time.time()
    best = next((x for x in res if x["ok"]), None)
    if best:
        DDUAN_ACTIVE = best["domain"]
        DDUAN_LATENCY = best["ms"]
    return res


def dduan_fetch_html(path):
    global DDUAN_ACTIVE
    order = [DDUAN_ACTIVE] + [x["domain"] for x in DDUAN_STATUSES if x["ok"]] + dduan_candidates()
    tried = set()
    for dom in order:
        if dom in tried:
            continue
        tried.add(dom)
        try:
            u = path if path.startswith("http") else f"{dom}{path}"
            req = urllib.request.Request(u, headers={"User-Agent": UA, "Referer": f"{dom}/"})
            with urllib.request.urlopen(req, timeout=10, context=SSL_CTX) as r:
                if r.status == 200:
                    html = r.read().decode("utf-8", "ignore")
                    if html:
                        DDUAN_ACTIVE = dom
                        return html
        except Exception:
            continue
    return ""


def dduan_parse_cards(html):
    out, seen = [], set()
    for m in re.finditer(r'<a\s+href="(/movie/[^"?#]+)"[^>]*>([\s\S]*?)</a>', html, re.I):
        p = m.group(1)
        if p in seen:
            continue
        inner = m.group(2)
        im = re.search(r'src="([^"]+)"', inner, re.I)
        am = re.search(r'alt="([^"]+)"', inner, re.I)
        if not im or not am:
            continue
        cover = im.group(1)
        if cover.startswith("//"): cover = "https:" + cover
        elif not cover.startswith("http"): cover = DDUAN_ACTIVE + cover
        title = am.group(1).replace("&amp;", "&").replace("&quot;", '"').replace("&#39;", "'").strip()
        seen.add(p)
        out.append({"path": p, "title": title, "cover": cover})
    return out


def dduan_list(cat="/movie", page=1, force=False):
    if cat == "/":
        path = "/" if page <= 1 else f"/movie/page/{page}"
    else:
        path = cat if page <= 1 else f"{cat}/page/{page}"
    now = time.time()
    if not force and path in DDUAN_LIST_CACHE:
        ts, items = DDUAN_LIST_CACHE[path]
        if now - ts < 1800 and items:
            return items
    items = dduan_parse_cards(dduan_fetch_html(path))
    if items:
        DDUAN_LIST_CACHE[path] = (now, items)
    return items


def dduan_search(q):
    return dduan_parse_cards(dduan_fetch_html("/search?q=" + urllib.parse.quote(q.strip())))


def dduan_sources(movie_path, force=False):
    now = time.time()
    if not force and movie_path in DDUAN_DETAIL_CACHE:
        ts, srcs = DDUAN_DETAIL_CACHE[movie_path]
        if now - ts < 1200 and srcs:
            return srcs
    html = dduan_fetch_html(movie_path)
    srcs = []
    idx = 1
    for m in re.finditer(r"switchSource\(\s*\d+\s*,\s*'([^']+)'\s*,\s*'([^']*)'\s*\)", html, re.I):
        eps = []
        for entry in m.group(1).split("#"):
            parts = entry.split("$")
            if len(parts) >= 2 and parts[1].strip().startswith("http"):
                eps.append({"label": parts[0].strip() or "正片", "url": parts[1].strip()})
            elif entry.strip().startswith("http"):
                eps.append({"label": "正片", "url": entry.strip()})
        if eps:
            srcs.append({"name": f"線路 {idx}", "episodes": eps})
            idx += 1
    if not srcs:
        urls = list(dict.fromkeys(re.findall(r'https?://[^\s"\'<>\\]+\.m3u8[^\s"\'<>\\]*', html, re.I)))
        if urls:
            srcs.append({"name": "預設線路", "episodes": [{"label": "正片" if len(urls) == 1 else f"第{i+1}集", "url": u} for i, u in enumerate(urls)]})
    if srcs:
        DDUAN_DETAIL_CACHE[movie_path] = (now, srcs)
    return srcs


# ---------- Bilibili API ----------
BILI_H = {"User-Agent": UA, "Referer": "https://www.bilibili.com/"}
BILI_OP = urllib.request.build_opener(
    urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()),
    urllib.request.HTTPSHandler(context=SSL_CTX)
)
BILI_INIT = [0.0]
BILI_BAD = re.compile(r"性感|黑丝|白丝|丝袜|肉丝|蕾丝|擦边|内衣|比基尼|泳装|大尺度|福利姬|诱惑|色情|情色|约炮|裸聊|娇喘|丰胸|乳头|胸部|热舞|低俗|情趣|少妇|嫩模|写真|博彩|赌博|黄片|成人", re.I)
BV_RE = re.compile(r"(BV[0-9A-Za-z]{10})")


def bili_headers():
    h = dict(BILI_H)
    ck = (CFG.get("biliCookie") or "").strip()
    if ck:
        h["Cookie"] = ck
    return h


def bili_get(url):
    h = bili_headers()
    if "Cookie" not in h and time.time() - BILI_INIT[0] > 1800:
        try:
            BILI_OP.open(urllib.request.Request("https://www.bilibili.com/", headers=h), timeout=6).read(200)
            BILI_INIT[0] = time.time()
        except Exception:
            pass
    return json.loads(BILI_OP.open(urllib.request.Request(url, headers=h), timeout=8).read().decode("utf-8", "ignore"))


def diversify_by_author(items, max_per_author=2, limit=24):
    counts = {}
    primary, overflow = [], []
    for it in items:
        a = (it.get("author") or "").strip().lower()
        c = counts.get(a, 0)
        if not a or c < max_per_author:
            counts[a] = c + 1
            primary.append(it)
        else:
            overflow.append(it)
    return (primary + overflow)[:limit]


def bili_search(q, page=1):
    if q in ("__popular__", "热门 精选 高能 必看"):
        d = bili_get(f"https://api.bilibili.com/x/web-interface/popular?pn={page}&ps=30")
        raw = (d.get("data") or {}).get("list") or []
    else:
        d = bili_get(f"https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword={urllib.parse.quote(q)}&page={page}")
        raw = (d.get("data") or {}).get("result") or []
    out = []
    for it in raw:
        bv = it.get("bvid") or ""
        if not bv:
            continue
        t = re.sub(r"<[^>]+>", "", it.get("title") or "").replace("&amp;", "&").replace("&quot;", '"').replace("&lt;", "<").replace("&gt;", ">")
        if BILI_BAD.search(t):
            continue
        pic = it.get("pic") or ""
        if pic.startswith("//"): pic = "https:" + pic
        elif pic.startswith("http://"): pic = "https://" + pic[7:]
        dur = it.get("duration") or ""
        if isinstance(dur, int):
            m, s = divmod(dur, 60)
            h, m = divmod(m, 60)
            dur = f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"
        author = (it.get("owner") or {}).get("name") or it.get("author") or ""
        out.append({"bvid": bv, "cid": it.get("cid") or 0, "title": t, "pic": pic, "dur": str(dur), "author": author})
    return diversify_by_author(out, max_per_author=2, limit=24)


def bili_play_url(bvid, cid=0):
    if not cid:
        v = bili_get(f"https://api.bilibili.com/x/web-interface/view?bvid={urllib.parse.quote(bvid)}")
        cid = (v.get("data") or {}).get("cid") or 0
    if not cid:
        return ""
    qns = (80, 64, 32, 16) if CFG.get("biliCookie") else (64, 32, 16)
    for qn in qns:
        p = bili_get(f"https://api.bilibili.com/x/player/playurl?bvid={urllib.parse.quote(bvid)}&cid={cid}&qn={qn}&fnval=1&platform=html5&high_quality=1")
        durl = (p.get("data") or {}).get("durl") or []
        if durl and durl[0].get("url"):
            return durl[0]["url"]
    return ""


def resolve_custom_video(inp, custom_title=""):
    inp = (inp or "").strip()
    if not inp:
        return None
    m = BV_RE.search(inp)
    bvid = m.group(1) if m else None
    if not bvid and ("b23.tv" in inp or inp.startswith("http")):
        try:
            r = BILI_OP.open(urllib.request.Request(inp, headers=BILI_H), timeout=6)
            m2 = BV_RE.search(r.geturl())
            if m2:
                bvid = m2.group(1)
        except Exception:
            pass
    if bvid:
        try:
            d = bili_get(f"https://api.bilibili.com/x/web-interface/view?bvid={bvid}").get("data") or {}
            pic = d.get("pic") or ""
            if pic.startswith("//"): pic = "https:" + pic
            elif pic.startswith("http://"): pic = "https://" + pic[7:]
            return {"id": str(uuid.uuid4()), "title": custom_title or d.get("title") or bvid, "type": "bili", "target": bvid, "cover": pic, "author": (d.get("owner") or {}).get("name") or ""}
        except Exception:
            return {"id": str(uuid.uuid4()), "title": custom_title or bvid, "type": "bili", "target": bvid, "cover": "", "author": ""}
    if inp.startswith(("http://", "https://")):
        return {"id": str(uuid.uuid4()), "title": custom_title or inp.rsplit("/", 1)[-1].split("?")[0] or "自定義影片", "type": "url", "target": inp, "cover": "", "author": ""}
    return None


# ---------- YouTube Search API (no API key needed) ----------
YT_CACHE = {}  # query -> (ts, items)


def yt_walk_videos(obj, out, seen):
    if isinstance(obj, dict):
        vr = obj.get("videoRenderer")
        if isinstance(vr, dict):
            vid = vr.get("videoId") or ""
            if vid and len(vid) == 11 and vid not in seen:
                seen.add(vid)
                runs = (vr.get("title") or {}).get("runs") or []
                title = "".join(r.get("text", "") for r in runs).strip()
                owner_runs = (vr.get("ownerText") or {}).get("runs") or []
                author = "".join(r.get("text", "") for r in owner_runs).strip()
                dur = (vr.get("lengthText") or {}).get("simpleText") or ""
                if not dur:
                    badges = vr.get("badges") or []
                    if any("LIVE" in str(b).upper() or "直播" in str(b) for b in badges):
                        dur = "LIVE"
                if title:
                    out.append({
                        "id": vid,
                        "title": title,
                        "author": author,
                        "dur": dur,
                        "pic": f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg",
                    })
            return
        for v in obj.values():
            yt_walk_videos(v, out, seen)
    elif isinstance(obj, list):
        for it in obj:
            yt_walk_videos(it, out, seen)


def yt_search(q):
    q = (q or "").strip()
    if not q:
        return []
    now = time.time()
    if q in YT_CACHE and now - YT_CACHE[q][0] < 900:
        return YT_CACHE[q][1]
    try:
        u = "https://www.youtube.com/results?search_query=" + urllib.parse.quote(q)
        req = urllib.request.Request(u, headers={"User-Agent": UA, "Accept-Language": "zh-TW,zh;q=0.9,en;q=0.8"})
        html = urllib.request.urlopen(req, timeout=10, context=SSL_CTX).read().decode("utf-8", "ignore")
        m = re.search(r"var ytInitialData = (\{.*?\});</script>", html)
        if not m:
            return []
        data = json.loads(m.group(1))
        out, seen = [], set()
        yt_walk_videos(data, out, seen)
        out = diversify_by_author(out, max_per_author=1, limit=28)
        if out:
            YT_CACHE[q] = (now, out)
        return out
    except Exception:
        return []


def rewrite_m3u8(text, base, ref=""):
    out = []
    for l in text.splitlines():
        s = l.strip()
        if not s:
            out.append(l)
        elif s.startswith("#"):
            out.append(re.sub(r'URI="([^"]+)"', lambda m: 'URI="/p?u=%s%s"' % (
                urllib.parse.quote(urllib.parse.urljoin(base, m.group(1)), safe=""),
                "&r=" + urllib.parse.quote(ref, safe="") if ref else ""
            ), l))
        else:
            u = urllib.parse.urljoin(base, s)
            out.append("/p?u=" + urllib.parse.quote(u, safe="") + ("&r=" + urllib.parse.quote(ref, safe="") if ref else ""))
    return "\n".join(out) + "\n"


# ---------- HTTP Handler ----------
class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def send_json(self, obj, code=200):
        raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def send_file(self, fn, ctype):
        p = os.path.join(RES_DIR, fn)
        if not os.path.exists(p):
            self.send_json({"ok": False, "error": "not found"}, 404)
            return
        raw = open(p, "rb").read()
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def read_json(self):
        n = int(self.headers.get("Content-Length") or "0")
        if n <= 0 or n > 2_000_000:
            return {}
        return json.loads(self.rfile.read(n).decode("utf-8", "ignore") or "{}")

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.end_headers()

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        path = u.path
        qs = {k: v[0] for k, v in urllib.parse.parse_qs(u.query).items()}

        if path == "/":
            return self.send_file("tv.html", "text/html; charset=utf-8")
        if path == "/remote":
            return self.send_file("remote.html", "text/html; charset=utf-8")
        if path == "/hls.min.js":
            return self.send_file("hls.min.js", "application/javascript")
        if path == "/qrcode.js":
            return self.send_file("qrcode.min.js", "application/javascript")
        if path == "/logo.png":
            return self.send_file("logo.png", "image/png")

        if path == "/api/events":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "keep-alive")
            self.end_headers()
            q = queue.Queue(maxsize=100)
            with SSE_LOCK:
                SSE_CLIENTS.add(q)
            try:
                self.wfile.write(b": connected\n\n")
                self.wfile.flush()
                while True:
                    try:
                        msg = q.get(timeout=20)
                        self.wfile.write(f"data: {msg}\n\n".encode("utf-8"))
                        self.wfile.flush()
                    except queue.Empty:
                        self.wfile.write(b": ping\n\n")
                        self.wfile.flush()
            except Exception:
                pass
            finally:
                with SSE_LOCK:
                    SSE_CLIENTS.discard(q)
            return

        if path.startswith("/c/"):
            cmd = path[3:].strip()
            if cmd == "vol_up":
                v, _ = get_mac_volume()
                set_mac_volume(v + 5)
            elif cmd == "vol_down":
                v, _ = get_mac_volume()
                set_mac_volume(v - 5)
            elif cmd == "mute":
                toggle_mac_mute()
            else:
                broadcast("cmd", {"cmd": cmd})
            return self.send_json({"ok": True, "cmd": cmd})

        if path == "/api/mouse":
            broadcast("mouse", {
                "dx": float(qs.get("dx", "0") or 0),
                "dy": float(qs.get("dy", "0") or 0),
                "b": int(qs.get("b", "0") or 0),
                "s": int(qs.get("s", "0") or 0),
            })
            return self.send_json({"ok": True})

        if path == "/api/volume":
            if "v" in qs:
                set_mac_volume(int(qs["v"]))
            vol, muted = get_mac_volume()
            return self.send_json({"ok": True, "volume": vol, "muted": muted})

        if path == "/api/state":
            vol, muted = get_mac_volume()
            return self.send_json({
                "ok": True,
                "screen": TV_STATE["screen"],
                "title": TV_STATE["title"],
                "volume": vol,
                "muted": muted,
                "ip": lan_ip(),
                "port": PORT,
                "remoteUrl": f"http://{lan_ip()}:{PORT}/remote",
                "channelCount": len(get_all_channels()),
                "biliLoggedIn": bool(CFG.get("biliCookie")),
                "dduanActive": DDUAN_ACTIVE,
                "dduanLatency": DDUAN_LATENCY,
            })

        if path == "/api/config":
            chs = get_all_channels()
            with CFG_LOCK:
                out = {
                    "ok": True,
                    "liveSources": CFG["liveSources"],
                    "customChannelsText": CFG["customChannelsText"],
                    "biliCategories": CFG["biliCategories"],
                    "customVideos": CFG["customVideos"],
                    "dduanDomains": CFG["dduanDomains"],
                    "channels": chs[:400],
                    "totalChannels": len(chs),
                }
            return self.send_json(out)

        if path == "/api/bili/search":
            q = qs.get("q", "").strip()
            page = int(qs.get("page", "1") or 1)
            return self.send_json({"ok": True, "items": bili_search(q, page) if q else []})

        if path == "/api/bili/playurl":
            bv = qs.get("bvid", "").strip()
            cid = int(qs.get("cid", "0") or 0)
            u_play = bili_play_url(bv, cid) if bv else ""
            return self.send_json({"ok": bool(u_play), "url": u_play})

        if path == "/api/yt/search":
            q = qs.get("q", "").strip()
            return self.send_json({"ok": True, "items": yt_search(q)})

        if path == "/api/dduan/list":
            cat = qs.get("cat", "/movie")
            page = int(qs.get("page", "1") or 1)
            return self.send_json({"ok": True, "active": DDUAN_ACTIVE, "items": dduan_list(cat, page)})

        if path == "/api/dduan/search":
            q = qs.get("q", "").strip()
            items = dduan_search(q) if q else dduan_list("/movie", 1)
            return self.send_json({"ok": True, "items": items[:24]})

        if path == "/api/dduan/detail":
            mp = qs.get("path", "").strip()
            return self.send_json({"ok": True, "active": DDUAN_ACTIVE, "sources": dduan_sources(mp)})

        if path == "/api/dduan/domains":
            with CFG_LOCK:
                custom = list(CFG.get("dduanDomains") or [])
            return self.send_json({"ok": True, "active": DDUAN_ACTIVE, "latency": DDUAN_LATENCY, "custom": custom, "statuses": DDUAN_STATUSES})

        if path == "/p":
            target = qs.get("u", "")
            ref = qs.get("r", "")
            if not target.startswith(("http://", "https://")):
                return self.send_json({"ok": False}, 400)
            try:
                h = {"User-Agent": UA}
                if ref:
                    h["Referer"] = ref
                if self.headers.get("Range"):
                    h["Range"] = self.headers["Range"]
                req = urllib.request.Request(target, headers=h)
                with urllib.request.urlopen(req, timeout=12, context=SSL_CTX) as r:
                    ct = r.headers.get("Content-Type") or "application/octet-stream"
                    final_url = r.geturl()
                    if ".m3u8" in final_url.lower() or "mpegurl" in ct.lower():
                        body = rewrite_m3u8(r.read().decode("utf-8", "ignore"), final_url, ref).encode("utf-8")
                        self.send_response(200)
                        self.send_header("Content-Type", "application/vnd.apple.mpegurl")
                        self.send_header("Content-Length", str(len(body)))
                        self.send_header("Access-Control-Allow-Origin", "*")
                        self.end_headers()
                        self.wfile.write(body)
                        return
                    self.send_response(r.status)
                    self.send_header("Content-Type", ct)
                    if r.headers.get("Content-Length"):
                        self.send_header("Content-Length", r.headers["Content-Length"])
                    if r.headers.get("Content-Range"):
                        self.send_header("Content-Range", r.headers["Content-Range"])
                    self.send_header("Accept-Ranges", "bytes")
                    self.send_header("Access-Control-Allow-Origin", "*")
                    self.end_headers()
                    while True:
                        chunk = r.read(65536)
                        if not chunk:
                            break
                        self.wfile.write(chunk)
            except Exception:
                try:
                    self.send_response(502)
                    self.end_headers()
                except Exception:
                    pass
            return

        return self.send_json({"ok": False, "error": "Not Found"}, 404)

    def do_POST(self):
        u = urllib.parse.urlparse(self.path)
        path = u.path
        j = self.read_json()

        if path == "/api/state":
            if "screen" in j: TV_STATE["screen"] = str(j["screen"])
            if "title" in j: TV_STATE["title"] = str(j["title"])
            return self.send_json({"ok": True})

        if path == "/api/live/source":
            url = (j.get("url") or "").strip()
            if not url:
                return self.send_json({"ok": False, "error": "請輸入訂閱網址"}, 400)
            with CFG_LOCK:
                CFG["liveSources"].insert(0, {"id": str(uuid.uuid4()), "name": (j.get("name") or "自定義訂閱").strip(), "url": url, "enabled": True})
                save_config_locked()
            cnt, msg = refresh_channels()
            return self.send_json({"ok": True, "count": cnt, "msg": msg})

        if path == "/api/live/source/delete":
            with CFG_LOCK:
                CFG["liveSources"] = [s for s in CFG["liveSources"] if s["id"] != j.get("id")]
                save_config_locked()
            cnt, msg = refresh_channels()
            return self.send_json({"ok": True, "count": cnt, "msg": msg})

        if path == "/api/live/source/toggle":
            with CFG_LOCK:
                for s in CFG["liveSources"]:
                    if s["id"] == j.get("id"):
                        s["enabled"] = not s.get("enabled", True)
                save_config_locked()
            cnt, msg = refresh_channels()
            return self.send_json({"ok": True, "count": cnt, "msg": msg})

        if path == "/api/live/custom":
            with CFG_LOCK:
                CFG["customChannelsText"] = j.get("text") or ""
                save_config_locked()
            broadcast("config_updated")
            return self.send_json({"ok": True, "count": len(get_all_channels())})

        if path == "/api/live/refresh":
            cnt, msg = refresh_channels()
            return self.send_json({"ok": True, "count": cnt, "msg": msg})

        if path == "/api/live/play":
            broadcast("play_channel", j)
            return self.send_json({"ok": True})

        if path == "/api/bili/cookie":
            ck = (j.get("cookie") or "").strip()
            with CFG_LOCK:
                CFG["biliCookie"] = ck
                save_config_locked()
            broadcast("config_updated")
            return self.send_json({"ok": True, "loggedIn": bool(ck)})

        if path == "/api/bili/search_tv":
            q = (j.get("q") or "").strip()
            if q:
                broadcast("search_bili", {"q": q})
            return self.send_json({"ok": True})

        if path == "/api/bili/category":
            name = (j.get("name") or "").strip()
            if not name:
                return self.send_json({"ok": False, "error": "請輸入分類名"}, 400)
            with CFG_LOCK:
                CFG["biliCategories"].insert(0, {"id": str(uuid.uuid4()), "name": name, "keyword": (j.get("keyword") or name).strip()})
                save_config_locked()
            broadcast("config_updated")
            return self.send_json({"ok": True})

        if path == "/api/bili/category/delete":
            with CFG_LOCK:
                CFG["biliCategories"] = [c for c in CFG["biliCategories"] if c["id"] != j.get("id")] or list(DEFAULT_BILI_CATS)
                save_config_locked()
            broadcast("config_updated")
            return self.send_json({"ok": True})

        if path == "/api/bili/play":
            bv = (j.get("bvid") or "").strip()
            title = (j.get("title") or "").strip()
            cid = int(j.get("cid") or 0)
            if bv:
                broadcast("play_bili", {"bvid": bv, "cid": cid, "title": title or bv})
                return self.send_json({"ok": True, "title": title or bv})
            res = resolve_custom_video(j.get("input") or "", title)
            if not res:
                return self.send_json({"ok": False, "error": "無法解析連結或 BV 號"}, 400)
            if res["type"] == "bili":
                broadcast("play_bili", {"bvid": res["target"], "cid": 0, "title": res["title"]})
            else:
                broadcast("play_url", {"url": res["target"], "title": res["title"], "referer": ""})
            return self.send_json({"ok": True, "title": res["title"]})

        if path == "/api/video/add":
            res = resolve_custom_video(j.get("input") or "", j.get("title") or "")
            if not res:
                return self.send_json({"ok": False, "error": "無法解析連結"}, 400)
            with CFG_LOCK:
                CFG["customVideos"] = [v for v in CFG["customVideos"] if v["target"] != res["target"]]
                CFG["customVideos"].insert(0, res)
                save_config_locked()
            broadcast("config_updated")
            return self.send_json({"ok": True, "title": res["title"]})

        if path == "/api/video/delete":
            with CFG_LOCK:
                CFG["customVideos"] = [v for v in CFG["customVideos"] if v["id"] != j.get("id")]
                save_config_locked()
            broadcast("config_updated")
            return self.send_json({"ok": True})

        if path == "/api/dduan/domains":
            if "text" in j:
                doms = [l.strip().rstrip("/") for l in (j.get("text") or "").splitlines() if l.strip().startswith("http")]
                with CFG_LOCK:
                    CFG["dduanDomains"] = doms
                    save_config_locked()
            DDUAN_LIST_CACHE.clear()
            DDUAN_DETAIL_CACHE.clear()
            statuses = dduan_refresh_domains()
            broadcast("config_updated")
            return self.send_json({"ok": True, "active": DDUAN_ACTIVE, "statuses": statuses})

        if path == "/api/yt/play":
            vid = (j.get("id") or "").strip()
            title = (j.get("title") or "YouTube").strip()
            if not vid:
                return self.send_json({"ok": False, "error": "無效的影片 ID"}, 400)
            broadcast("play_yt", {"id": vid, "title": title})
            return self.send_json({"ok": True})

        if path == "/api/dduan/play":
            mp = (j.get("path") or "").strip()
            title = (j.get("title") or "低端影視").strip()
            srcs = dduan_sources(mp)
            chosen = ""
            for s in srcs:
                u0 = s["episodes"][0]["url"] if s.get("episodes") else ""
                if u0 and is_stream_alive(u0, f"{DDUAN_ACTIVE}/"):
                    chosen = u0
                    break
            if not chosen and srcs and srcs[0].get("episodes"):
                chosen = srcs[0]["episodes"][0]["url"]
            if not chosen:
                return self.send_json({"ok": False, "error": "暫無可用播放源"}, 400)
            broadcast("play_url", {"url": chosen, "title": title, "referer": f"{DDUAN_ACTIVE}/"})
            return self.send_json({"ok": True})

        return self.send_json({"ok": False, "error": "Not Found"}, 404)


def bg_scheduler():
    time.sleep(2)
    try:
        dduan_refresh_domains()
        broadcast("config_updated")
    except Exception:
        pass
    if not CACHED_CHANNELS or (time.time() * 1000 - CFG.get("lastRefreshTime", 0)) > 12 * 3600 * 1000:
        try:
            refresh_channels()
        except Exception:
            pass
    while True:
        time.sleep(6 * 3600)
        try:
            dduan_refresh_domains()
            if (time.time() * 1000 - CFG.get("lastRefreshTime", 0)) > 12 * 3600 * 1000:
                refresh_channels()
        except Exception:
            pass


if __name__ == "__main__":
    load_config()
    threading.Thread(target=bg_scheduler, daemon=True).start()
    srv = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    print(f"KuwanTV macOS server listening on http://{lan_ip()}:{PORT}", flush=True)
    srv.serve_forever()
