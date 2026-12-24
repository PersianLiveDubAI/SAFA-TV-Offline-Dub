#!/usr/bin/env python3
"""Issue a device-bound SAFA TV activation code. Keep the matching private PEM secret."""
import argparse, base64, time
from pathlib import Path
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

p = argparse.ArgumentParser()
p.add_argument("--device-id", required=True, help="Device ID shown on SAFA TV activation screen")
p.add_argument("--days", type=int, default=365, help="Activation validity in days")
p.add_argument("--private-key", default="safa-activation-private.pem")
args = p.parse_args()
if args.days < 1:
    raise SystemExit("--days must be at least 1")
key = serialization.load_pem_private_key(Path(args.private_key).read_bytes(), password=None)
expiry = int(time.time() * 1000) + args.days * 24 * 60 * 60 * 1000
payload = f"{args.device_id}|{expiry}".encode()
sig = key.sign(payload, padding.PKCS1v15(), hashes.SHA256())
token = base64.urlsafe_b64encode(sig).decode().rstrip("=")
print(f"{expiry}.{token}")
