#!/bin/sh
# place content window (left) and control bar (right); bar width depends on ~/.barstate (open|closed)
export DISPLAY=:0
S=$(cat /home/tv/.barstate 2>/dev/null || echo open)
if [ "$S" = closed ]; then SB=90; else SB=340; fi
CW=$((1920-SB))
for id in $(xdotool search --onlyvisible --class tvmain 2>/dev/null | head -1); do xdotool windowmove $id 0 0 windowsize $id $CW 1080; done
for id in $(xdotool search --onlyvisible --class tvbar 2>/dev/null | head -1); do xdotool windowmove $id $CW 0 windowsize $id $SB 1080; done
for id in $(xdotool search --onlyvisible --class Kodi 2>/dev/null); do xdotool windowmove $id 0 0 windowsize $id $CW 1080; done
