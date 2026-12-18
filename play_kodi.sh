#!/bin/sh
# Play a local file directly in Kodi: play_kodi.sh <full_path>
export DISPLAY=:0 LD_LIBRARY_PATH=/home/tv/.kodi/lib
if ! pgrep -x kodi.bin >/dev/null; then
  setsid kodi --standalone >/dev/null 2>&1 </dev/null &
  i=0
  while [ $i -lt 40 ]; do
    if xdotool search --onlyvisible --class Kodi >/dev/null 2>&1 && ss -uln 2>/dev/null | grep -q ':9777 '; then
      sleep 0.4
      break
    fi
    sleep 0.25
    i=$((i+1))
  done
  sh /home/tv/layout.sh >/dev/null 2>&1 &
fi
python3 /home/tv/kodi_send.py "PlayMedia(\"$1\")"
