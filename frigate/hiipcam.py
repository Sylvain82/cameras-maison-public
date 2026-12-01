#!/usr/bin/env python3
"""
Relais vidéo pour les interphones TMEZON / HiIpcam (puces HiSilicon hi3510), destiné à go2rtc / Frigate.

L'interphone n'a pas de RTSP : il envoie sa vidéo sur son port web (/livestream/11 principal,
/livestream/12 léger) dans un format maison. Ce script s'y connecte et écrit la vidéo H.264
brute (Annex B) sur la sortie standard, que go2rtc sait lire avec une source « exec: ».
Même logique que HiIpcamBridge.kt dans l'application Android. Le son (G.711) est ignoré.

Usage : hiipcam.py HOTE MOT_DE_PASSE [--port 80] [--user admin] [--path /livestream/11]
"""
import argparse
import re
import socket
import struct
import sys


def read_block(f):
    """Lit un bloc d'en-têtes texte jusqu'à la ligne vide."""
    buf = bytearray()
    while not buf.endswith(b"\r\n\r\n"):
        b = f.read(1)
        if not b:
            raise IOError("Fin du flux")
        buf += b
        if len(buf) > 16384:
            raise IOError("En-tête trop long")
    return buf.decode("latin-1")


def read_exact(f, n):
    data = f.read(n)
    if len(data) != n:
        raise IOError("Fin du flux")
    return data


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("host")
    p.add_argument("password")
    p.add_argument("--port", type=int, default=80)
    p.add_argument("--user", default="admin")
    p.add_argument("--path", default="/livestream/11")
    a = p.parse_args()

    sock = socket.create_connection((a.host, a.port), timeout=10)
    body = "Cseq: 1\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n"
    req = (
        f"GET {a.path}?action=play&media=video_audio_data HTTP/1.1\r\n"
        "User-Agent: HiIpcam/V100R003 VodClient/1.0.0\r\nConnection: Keep-Alive\r\n"
        f"Cache-Control: no-cache\r\nAuthorization: {a.user} {a.password}\r\n"
        f"Content-Length: {len(body)}\r\n\r\n{body}"
    )
    sock.sendall(req.encode("latin-1"))
    f = sock.makefile("rb", buffering=256 * 1024)

    status = read_block(f)
    if " 200 " not in status.split("\r\n")[0]:
        sys.exit("Mot de passe refusé par l'interphone" if " 401" in status else "Flux refusé : " + status.split("\r\n")[0])
    read_block(f)  # 2e bloc : Session, description des pistes, Transport

    out = sys.stdout.buffer
    started = False
    while True:
        # Paquet : '$', canal, 2 octets réservés, longueur sur 4 octets, puis paquet RTP.
        if read_exact(f, 1) != b"$":
            continue
        read_exact(f, 3)
        (length,) = struct.unpack(">I", read_exact(f, 4))
        if length <= 12 or length > 4_000_000:
            raise IOError("Paquet invalide")
        pkt = read_exact(f, length)
        if pkt[1] & 0x7F != 96:
            continue  # son ou autre
        frame = pkt[12 + 4 * (pkt[0] & 0x0F):]  # image H.264 entière, avec ses codes de début
        if not started:
            # On attend la première image clé (avec SPS, type 7) pour démarrer proprement.
            if not any(m[0] & 0x1F == 7 for m in re.findall(rb"\x00\x00\x01(.)", frame, re.S)):
                continue
            started = True
        out.write(frame)
        out.flush()


if __name__ == "__main__":
    try:
        main()
    except (BrokenPipeError, KeyboardInterrupt):
        pass
    except OSError as e:  # coupure : go2rtc relance le script à la prochaine demande
        sys.exit(f"hiipcam : {e}")
