#!/usr/bin/env python3
"""Tiny Kodi EventServer client: python3 kodi_send.py 'Builtin(args)'"""
import socket, struct, sys
def pkt(t, payload, seq=1, uid=0x1234):
    return b"XBMC" + bytes([2, 0]) + struct.pack(">HIIHI", t, seq, 1, len(payload), uid) + b"\0" * 10 + payload
def send(builtin):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    helo = b"TVRemote\0" + bytes([0]) + struct.pack(">H", 0) + struct.pack(">II", 0, 0) + b""
    s.sendto(pkt(1, helo), ("127.0.0.1", 9777))
    s.sendto(pkt(0x0A, bytes([1]) + builtin.encode() + b"\0", 2), ("127.0.0.1", 9777))
if __name__ == "__main__": send(sys.argv[1])
