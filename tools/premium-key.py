#!/usr/bin/env python3
"""
Make a Firmament Premium licence key.

    pip install cryptography
    python3 premium-key.py /path/to/firmament-premium-private.pem "Buyer Name or email"

Prints a key like FM1.xxxx.yyyy for the buyer to paste into Firmament (Get Premium > Enter licence key).
The private key must never be committed or shared: anyone with it can make keys.
"""
import base64, json, sys, datetime
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

def b64(b): return base64.urlsafe_b64encode(b).rstrip(b"=").decode()

if len(sys.argv) != 3:
    sys.exit(__doc__)
with open(sys.argv[1], "rb") as f:
    priv = serialization.load_pem_private_key(f.read(), password=None)
payload = json.dumps({"n": sys.argv[2], "d": datetime.date.today().isoformat()}, separators=(",", ":")).encode()
sig = priv.sign(payload, ec.ECDSA(hashes.SHA256()))
print("FM1." + b64(payload) + "." + b64(sig))
