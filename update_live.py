#!/usr/bin/env python3
"""Refresh live TV list: open-source IPTV playlists -> keep only stable HLS channels -> XMLTV program guide.
Sources: Guovin/iptv-api (CN), iptv-org (US/UK/JP/KR/news), fanmingming/live + epg.kanya.io + iptv-epg.org (EPG).
Output in $TVBASE/live: channels.json, epg.json (written atomically; previous list kept if update is bad)."""
import os, re, json, time, gzip, calendar, urllib.request as U, urllib.parse as UP, xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
BASE = os.environ.get("TVBASE", os.path.expanduser("~")); OUT = os.path.join(BASE, "live"); os.makedirs(OUT, exist_ok=True)
PX = "https://gh-proxy.com/https://raw.githubusercontent.com/"
IO = "https://iptv-org.github.io/iptv/"
CN_PLAYLISTS = [
    (PX + "YanG-1989/m3u/main/Gather.m3u", True),
    (PX + "Kimentanm/aptv/master/m3u/iptv.m3u", True),
    (IO + "countries/cn.m3u", True),
    (IO + "countries/hk.m3u", True),
    (IO + "countries/tw.m3u", True),
]
CN_EPG = PX + "fanmingming/live/main/e.xml"
UA = {"User-Agent": "Mozilla/5.0"}
KEEP = ("卫视", "港", "台", "体育", "电影", "少儿", "广东", "纪录", "综合")
MAXTRY = 3
# (label, playlist url, epg urls, only-news-filter)
REGIONS = [
 ("欧美", IO + "countries/us.m3u", ["https://epg.kanya.io/us/guide.xml.gz"], False),
 ("欧美", IO + "countries/uk.m3u", [], False),
 ("欧美", IO + "categories/news.m3u", [], True),
 ("日本", IO + "countries/jp.m3u", ["https://iptv-epg.org/files/epg-jp.xml.gz"], False),
 ("韩国", IO + "countries/kr.m3u", ["https://iptv-epg.org/files/epg-kr.xml.gz"], False),
]
GROUPS = {"News": "新闻", "Movies": "电影", "Entertainment": "综艺", "Series": "剧集", "Sports": "体育", "Documentary": "纪录",
          "Kids": "少儿", "Animation": "少儿", "Music": "音乐", "Comedy": "喜剧", "Science": "科学", "General": "综合", "Education": "教育", "Weather": "天气"}
GENERAL_ONLY = ("日本", "韩国")          # these regions keep the "General" group; US/UK General is mostly junk
NEWS_IDS = (".us", ".uk", ".qa", ".de", ".fr", ".ca", ".au", ".ie", ".jp", ".kr")
PER_GROUP = 40
BLOCK = re.compile(r"cctv|cetv|央视|央視|中央电视|中央電視|中国教育电视台", re.I)
SHOP = re.compile(r"购物|購物|shop|qvc|gstv|tvsn|ショッピング|ショップ|ジャパネット|쇼핑|홈쇼핑|home\s*mall|剁手", re.I)

def get(url, timeout=8, n=None, rng=None, ref=None):
    h = dict(UA)
    if rng: h["Range"] = rng
    if ref: h["Referer"] = ref
    r = U.urlopen(U.Request(url, headers=h), timeout=timeout)
    return r.geturl(), (r.read(n) if n else r.read())

def alive(url, ref=None, depth=0):
    """Stable only: >=3 segments from ONE directory, and 2 segments download faster than realtime."""
    try:
        final, b = get(url, 6, 300000, ref=ref)
        t = b.decode("utf-8", "ignore")
        if not t.startswith("#EXTM3U"): return False
        lines = [l.strip() for l in t.splitlines() if l.strip()]
        if "#EXT-X-STREAM-INF" in t:
            if depth >= 2: return False
            first = next(l for l in lines if not l.startswith("#"))
            return alive(UP.urljoin(final, first), ref, depth + 1)
        segs, durs, d = [], [], 0.0
        for l in lines:
            if l.startswith("#EXTINF:"):
                try: d = float(l[8:].split(",")[0])
                except ValueError: d = 0.0
            elif not l.startswith("#"):
                segs.append(UP.urljoin(final, l)); durs.append(d or 6.0)
        if len(segs) < 3: return False
        if len({UP.urlparse(x).path.rsplit("/", 1)[0] for x in segs}) != 1: return False
        t0 = time.time(); total = 0
        for sg in segs[:2]:
            _, data = get(sg, 10, 6_000_000, ref=ref); total += len(data)
        return total > 50_000 and (time.time() - t0) < 0.6 * sum(durs[:2])
    except Exception:
        return False

def norm(s): return re.sub(r"[\s\-_]|高清|超清|标清|HD|频道", "", s).upper()

def parse_playlist(text):
    """-> [(group, name, url, tvg-id, referer)]"""
    out, cur = [], None
    for l in text.splitlines():
        l = l.strip()
        if l.startswith("#EXTINF"):
            g = re.search(r'group-title="([^"]*)"', l); i = re.search(r'tvg-id="([^"]*)"', l); r = re.search(r'http-referrer="([^"]*)"', l)
            cur = [g.group(1) if g else "", l.rsplit(",", 1)[-1].strip(), i.group(1) if i else "", r.group(1) if r else ""]
        elif l.lower().startswith("#extvlcopt:http-referrer=") and cur:
            cur[3] = l.split("=", 1)[1]
        elif l and not l.startswith("#") and cur:
            if cur[0] and "更新" not in cur[0]: out.append((cur[0], cur[1], l, cur[2], cur[3]))
            cur = None
    return out

def ts(s):
    t = time.strptime(s[:14], "%Y%m%d%H%M%S"); off = s[15:20] if len(s) > 15 else "+0800"
    sign = 1 if off[0] == "+" else -1
    return calendar.timegm(t) - sign * (int(off[1:3]) * 3600 + int(off[3:5]) * 60)

def load_xml(url, t=120):
    _, x = get(url, t)
    if x[:2] == b"\x1f\x8b": x = gzip.decompress(x)
    return ET.fromstring(x)

function cn_group(g, n):
    s = (g + " " + n).lower()
    if any(k in s for k in ("广东", "珠江", "南方", "广州", "深圳", "汕头", "潮州", "guangdong", "guangzhou", "shenzhen")): return "广东频道"
    if "卫视" in s or "衛視" in s: return "卫视频道"
    if any(k in s for k in ("少儿", "卡通", "动画", "动漫", "kids", "anim")): return "少儿频道"
    if any(k in s for k in ("电影", "影院", "剧场", "movie", "cinema")): return "电影频道"
    if any(k in s for k in ("体育", "sport")): return "体育频道"
    if any(k in s for k in ("港", "澳", "台", "凤凰", "翡翠", "明珠", "中天", "东森", "tvb", "hk", "tw")): return "港澳台"
    return "综合频道"

def main():
    print("playlist…", flush=True)
    chans = {}
    for src, relaxed in CN_PLAYLISTS:
        try: _, b = get(src, 45)
        except Exception as e: print("cn source failed", src, e, flush=True); continue
        for g, n, u, _i, ref in parse_playlist(b.decode("utf-8", "ignore")):
            if "付费" in g or "[" in u or "m3u8" not in u or SHOP.search(n) or SHOP.search(g) or BLOCK.search(n) or BLOCK.search(g): continue
            if not relaxed and not any(k in g for k in KEEP): continue
            name = re.sub(r"\s*[\(\[].*?[\)\]]", "", n).strip()
            if not name: continue
            k = norm(name) or name
            grp = cn_group(g, name)
            c = chans.setdefault(k, {"name": name, "group": grp, "urls": [], "ref": ref})
            if u not in c["urls"] and len(c["urls"]) < MAXTRY: c["urls"].append(u)
    cn_count = len(chans)

    # other regions
    epg_roots = []           # (root, region)
    for label, _src, epgs, _nf in REGIONS:
        for e in epgs:
            if not any(e == x[2] for x in epg_roots):
                try: epg_roots.append((load_xml(e), label, e))
                except Exception as ex: print("epg failed", e, ex, flush=True)
    epg_ids = set()
    for root, _l, _e in epg_roots:
        for c in root.iter("channel"): epg_ids.add(c.get("id"))
    seen = {}
    for label, src, _epgs, news_only in REGIONS:
        try: _, wb = get(src, 60)
        except Exception as e: print("source failed", src, e, flush=True); continue
        for g, n, u, cid, ref in parse_playlist(wb.decode("utf-8", "ignore")):
            g0 = g.split(";")[0]; zh = GROUPS.get(g0)
            if not zh or "[" in u or "m3u8" not in u or SHOP.search(n) or SHOP.search(cid) or BLOCK.search(n): continue
            if g0 == "General" and label not in GENERAL_ONLY: continue
            if news_only and not cid.split("@")[0].endswith(NEWS_IDS): continue
            has_epg = cid in epg_ids or cid.split("@")[0] in epg_ids
            if label == "欧美" and not (has_epg or g0 == "News"): continue
            name = re.sub(r"\s*[\(\[].*?[\)\]]", "", n).strip()
            c = seen.setdefault(cid or name, {"name": name, "group": f"{label}·{zh}", "urls": [], "epg": cid if has_epg else "", "other": True, "ref": ref})
            if u not in c["urls"] and len(c["urls"]) < 3: c["urls"].append(u)
    for k, c in seen.items(): chans["X:" + k] = c
    print(cn_count, "cn +", len(seen), "other candidate channels", flush=True)

    def check(c):
        ok = []
        for u in c["urls"]:
            if alive(u, c.get("ref") or None): ok.append(u)
            if len(ok) >= 2: break
        c["urls"] = ok; return c
    with ThreadPoolExecutor(4) as ex: res = [c for c in ex.map(check, chans.values()) if c["urls"]]
    order = {"广东": 0, "卫视": 1, "港澳台": 2, "电影": 3, "少儿": 4, "体育": 5, "综合": 6}
    def key(c):
        k = next((v for s, v in order.items() if s in c["group"]), 9)
        m = re.match(r"CCTV-?(\d+)", c["name"].upper())
        has_zh = 0 if re.search(r"[\u4e00-\u9fff]", c["name"]) else 1
        return (k, has_zh, int(m.group(1)) if m else 99, c["name"])
    cn = sorted([c for c in res if not c.get("other")], key=key)
    ot = sorted([c for c in res if c.get("other")], key=lambda c: (c["group"].split("·")[0] != "欧美", not c["epg"], c["name"]))
    cnt = {}; keep = []
    for c in ot:
        cnt[c["group"]] = cnt.get(c["group"], 0) + 1
        if cnt[c["group"]] <= PER_GROUP: keep.append(c)
    for c in cn: c["epg"] = norm(c["name"])
    res = cn + keep
    if len(res) < 20:
        print("too few working channels (%d), keeping previous list" % len(res), flush=True); return
    def save(name, obj):
        tmp = os.path.join(OUT, name + ".tmp"); json.dump(obj, open(tmp, "w"), ensure_ascii=False); os.replace(tmp, os.path.join(OUT, name))
    save("channels.json", res)
    print(len(res), "working channels", flush=True)

    # program guide
    epg = {}; now = time.time()
    def add(k, p):
        a, z = ts(p.get("start")), ts(p.get("stop"))
        if z < now - 3600 or a > now + 36 * 3600: return
        epg.setdefault(k, []).append([a, z, (p.findtext("title") or "").strip()])
    try:
        print("epg (cn)…", flush=True)
        root = load_xml(CN_EPG); want = {c["epg"] for c in cn}; idmap = {}
        for ch in root.iter("channel"):
            for dn in ch.findall("display-name"):
                k = norm(dn.text or "")
                if k in want: idmap[ch.get("id")] = k
        for p in root.iter("programme"):
            k = idmap.get(p.get("channel"))
            if k: add(k, p)
    except Exception as e: print("cn epg failed:", e, flush=True)
    wantmap = {}
    for c in keep:
        if c["epg"]:
            wantmap.setdefault(c["epg"], c["epg"]); wantmap.setdefault(c["epg"].split("@")[0], c["epg"])
    for root, _l, _e in epg_roots:
        for p in root.iter("programme"):
            k = wantmap.get(p.get("channel"))
            if k: add(k, p)
    for v in epg.values(): v.sort()
    save("epg.json", epg)
    print("epg for", len(epg), "channels", flush=True)
    open(os.path.join(OUT, "updated"), "w").write(str(int(time.time())))

if __name__ == "__main__":
    main()
