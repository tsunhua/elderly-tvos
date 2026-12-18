#!/bin/bash
# Usage: TV_HOST=tv@192.168.x.x SSH_OPTS="-i /path/to/key" bash deploy-launcher.sh
TV_HOST="${TV_HOST:-tv@192.168.0.106}"
O="${SSH_OPTS:--o BatchMode=yes}"
DIR="$(cd "$(dirname "$0")" && pwd)"
scp $O "$DIR"/launcher.html "$DIR"/more.html "$DIR"/media.html "$DIR"/bili.html "$DIR"/wifi.html "$DIR"/saver.html "$DIR"/live.html "$DIR"/bar.html "$DIR"/layout.sh "$DIR"/cdp.py "$DIR"/hls.min.js "$DIR"/qrcode.min.js "$DIR"/remote.html "$DIR"/kodi_send.py "$DIR"/bili.sh "$DIR"/media.sh "$DIR"/play_kodi.sh "$DIR"/remote.py "$DIR"/update_live.py "$DIR"/night_care.py "$DIR"/idle_guard.py "$TV_HOST":/home/tv/ || exit 1
scp -r $O "$DIR"/tvext "$TV_HOST":/home/tv/ || exit 1
[ -d "$DIR/ubol" ] && scp -r $O "$DIR"/ubol "$TV_HOST":/home/tv/ || true
ssh $O "$TV_HOST" 'bash -s' <<'REMOTE'
set -e
mkdir -p ~/.config/openbox ~/.config/tvbar ~/live
[ -f ~/.config/openbox/rc.xml ] || cp /etc/xdg/openbox/rc.xml ~/.config/openbox/rc.xml
python3 - <<'PY'
import os,re
p=os.path.expanduser('~/.config/openbox/rc.xml'); s=open(p).read()
s=re.sub(r'<keybind key="(F1|W-h|XF86HomePage)">.*?</keybind>','',s,flags=re.S)
go="python3 -c &quot;import urllib.request as u;u.urlopen('http://localhost:8080/c/home')&quot;"
kb=''.join(f'<keybind key="{k}"><action name="Execute"><command>{go}</command></action></keybind>' for k in ('F1','W-h','XF86HomePage'))
s=s.replace('</keyboard>',kb+'</keyboard>',1)
if 'class="tvmain"' not in s:
    rules='<application class="tvmain"><decor>no</decor></application><application class="tvbar"><decor>no</decor><focus>no</focus></application>'
    s=s.replace('</applications>',rules+'</applications>',1)
if 'F12' not in s:
    vol=''.join(f'<keybind key="{k}"><action name="Execute"><command>pactl set-sink-volume @DEFAULT_SINK@ {v}</command></action></keybind>' for k,v in (('F11','-5%'),('F12','+5%')))
    s=s.replace('</keyboard>',vol+'</keyboard>',1)
if 'class="Kodi"' not in s:
    s=s.replace('</applications>','<application class="Kodi"><decor>no</decor><maximized>no</maximized></application></applications>',1)
open(p,'w').write(s)
PY
cat > ~/.xinitrc <<'X'
xset s off
xset +dpms dpms 0 0 0
xsetroot -solid '#0b0f1a'
unclutter -idle 3 &
mkdir -p /home/tv/live
python3 /home/tv/remote.py &
python3 /home/tv/idle_guard.py &
openbox &
sleep 2
SB=340; W=1920; H=1080; CW=$((W-SB))
COMMON="--no-first-run --disable-infobars --noerrdialogs --disable-session-crashed-bubble --password-store=basic --autoplay-policy=no-user-gesture-required --deny-permission-prompts"
# right-hand control bar (own profile, own window)
( while true; do
    chromium --user-data-dir=/home/tv/.config/tvbar --class=tvbar $COMMON --disable-features=Translate,TranslateUI \
      --app=http://localhost:8080/bar --window-position=$CW,0 --window-size=$SB,$H
    sleep 2
  done ) &
# keep both windows exactly where they belong (width of the bar follows ~/.barstate)
( while true; do sh /home/tv/layout.sh; sleep 3; done ) &
# content window (ad blocker + control extension)
while true; do
  python3 - <<'PY' || true
import json,os
p=os.path.expanduser('~/.config/chromium/Default/Preferences')
try: j=json.load(open(p))
except Exception: j=None
if j is not None:
    w=j.setdefault('webkit',{}).setdefault('webprefs',{})
    w.update(default_font_size=24,default_fixed_font_size=20,minimum_font_size=20,minimum_logical_font_size=20)
    json.dump(j,open(p,'w'))
PY
  chromium --class=tvmain $COMMON --force-device-scale-factor=1.5 \
    --enable-features=VaapiVideoDecoder,VaapiIgnoreDriverChecks \
    --disable-features=DisableLoadExtensionCommandLineSwitch,Translate,TranslateUI,TranslateSubFrames --lang=zh-CN \
    --load-extension=/home/tv/tvext,/home/tv/ubol --remote-debugging-port=9222 --remote-allow-origins=http://localhost:9222 \
    --app=http://localhost:8080/ --window-position=0,0 --window-size=$CW,$H
  sleep 2
done
X
REMOTE
