#!/usr/bin/env python3
"""Sets up and asks the AmneziaWG server of the emulator test (amneziawg-go on interface awg0).

usage: awg-server.py keys <out dir>        make keys and the client's config, client-awg.conf
       awg-server.py configure <out dir>   give the running server its settings
       awg-server.py received              bytes the server got from the client
"""
import base64
import os
import socket
import subprocess
import sys

PORT = 55424
SOCKET = "/var/run/amneziawg/awg0.sock"
# Everything AmneziaWG 3.1 has: both ends must agree on these.
SETTINGS = {
    "S1": "30", "S2": "40", "S3": "20", "S4": "12",
    "H1": "100000-200000", "H2": "300000-400000", "H3": "500000-600000", "H4": "700000-800000",
    "HeaderProtectionKey": None,
    "ContentPaddingAddition": "10-60",
    "RandomTrailers": "on",
}
# Only what the client sends before its handshake.
CLIENT_SETTINGS = {"Jc": "4", "Jmin": "10", "Jmax": "50", "I1": "<r 2><b 0x858000010001000000000669636c6f756403636f6d0000010001>"}
UAPI = {"HeaderProtectionKey": "header_protection_key", "ContentPaddingAddition": "content_padding_addition", "RandomTrailers": "random_trailers"}


def key_pair():
    der = subprocess.run(["openssl", "genpkey", "-algorithm", "X25519", "-outform", "DER"], check=True, capture_output=True).stdout
    public = subprocess.run(["openssl", "pkey", "-inform", "DER", "-pubout", "-outform", "DER"], input=der, check=True, capture_output=True).stdout
    return der[-32:], public[-32:]


def ask(text):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(10)
        s.connect(SOCKET)
        s.sendall(text.encode())
        answer = b""
        while b"errno=" not in answer or not answer.endswith(b"\n\n"):
            part = s.recv(65536)
            if not part:
                break
            answer += part
    return answer.decode()


def make_keys(out):
    server_private, server_public = key_pair()
    client_private, client_public = key_pair()
    psk, protection = os.urandom(32), os.urandom(32)
    b64 = lambda b: base64.b64encode(b).decode()
    settings = dict(SETTINGS, HeaderProtectionKey=b64(protection))
    lines = ["[Interface]", "Address = 10.9.0.2/32", "DNS = 1.1.1.1", "PrivateKey = " + b64(client_private)]
    lines += ["%s = %s" % item for item in dict(CLIENT_SETTINGS, **settings).items()]
    lines += ["", "[Peer]", "PublicKey = " + b64(server_public), "PresharedKey = " + b64(psk)]
    lines += ["AllowedIPs = 0.0.0.0/0, ::/0", "Endpoint = 10.0.2.2:%d" % PORT, "PersistentKeepalive = 25-35"]
    with open(os.path.join(out, "client-awg.conf"), "w") as f:
        f.write("\n".join(lines) + "\n")
    uapi = ["set=1", "private_key=" + server_private.hex(), "listen_port=%d" % PORT]
    for name, value in settings.items():
        value = protection.hex() if name == "HeaderProtectionKey" else "1" if value == "on" else value
        uapi.append("%s=%s" % (UAPI.get(name, name.lower()), value))
    uapi += ["replace_peers=true", "public_key=" + client_public.hex(), "preshared_key=" + psk.hex(), "allowed_ip=10.9.0.2/32"]
    with open(os.path.join(out, "awg-server.uapi"), "w") as f:
        f.write("\n".join(uapi) + "\n\n")


if sys.argv[1] == "keys":
    make_keys(sys.argv[2])
elif sys.argv[1] == "configure":
    with open(os.path.join(sys.argv[2], "awg-server.uapi")) as f:
        answer = ask(f.read())
    if "errno=0" not in answer:
        sys.exit("the server refused its settings: " + answer.strip())
elif sys.argv[1] == "received":
    values = [line.split("=")[1] for line in ask("get=1\n\n").splitlines() if line.startswith("rx_bytes=")]
    print(values[0] if values else 0)
else:
    sys.exit(__doc__)
