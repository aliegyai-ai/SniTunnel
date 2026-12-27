#!/usr/bin/env python3
"""RDE Phase 4.5 — بناء EndpointEnvelope + توقيع Ed25519.

بيتوافق مع EnvelopeCodec.kt في الـapp: JSON canonical بدون حقل
signature_b64 بيتوقّع عليه، بعدين signature_b64 base64(sig) بيتضاف للـJSON النهائي.

الـendpoints بتيجي إما من ملف `endpoints.json` (template) أو interactive.

Usage:
    python3 update-channel/build-envelope.py \\
        --output update-channel/current.json \\
        --sec update-channel/.keys/rde-rendezvous.key \\
        --ttl-hours 168 \\
        --endpoints update-channel/endpoints.json
"""
import argparse
import base64
import json
import subprocess
import sys
import tempfile
import time
from pathlib import Path

CANONICAL_KEYS_ORDER = ["endpoints", "issued_at_ms", "expires_at_ms"]


def canonical_json(envelope: dict) -> str:
    """JSON بنفس التسلسل اللي EnvelopeCodec.kt بيعمله — بدون signature_b64."""
    out = {}
    for k in CANONICAL_KEYS_ORDER:
        out[k] = envelope[k]
    return json.dumps(out, separators=(",", ":"), ensure_ascii=False)


def sign_ed25519(sec_pem_path: Path, data: bytes) -> bytes:
    """يوقّع data بـopenssl + PKCS8 Ed25519 key."""
    with tempfile.NamedTemporaryFile(delete=False) as f:
        f.write(data)
        data_path = f.name
    try:
        proc = subprocess.run(
            ["openssl", "pkeyutl", "-sign", "-rawin",
             "-inkey", str(sec_pem_path), "-in", data_path],
            check=True, capture_output=True,
        )
        return proc.stdout
    finally:
        Path(data_path).unlink()


def load_endpoints(src: Path | None) -> list:
    if src and src.exists():
        return json.loads(src.read_text(encoding="utf-8"))
    # template default — يحطه المستخدم في endpoints.json بالقيم الحقيقية
    print(f"⚠️  مفيش endpoints file على المسار {src} — بستخدم template", file=sys.stderr)
    return [
        {
            "transport_id": "masque",
            "host": "snitunnel.site",
            "port": 443,
            "sni": "snitunnel.site",
            "extras": {"alpn": "h3"},
        },
        {
            "transport_id": "hysteria2",
            "host": "snitunnel.site",
            "port": 443,
            "sni": "yt3.ggpht.com",
            "extras": {},
        },
    ]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--output", type=Path, required=True)
    ap.add_argument("--sec", type=Path, required=True)
    ap.add_argument("--ttl-hours", type=int, default=168)
    ap.add_argument("--endpoints", type=Path, default=None,
                    help="JSON array of endpoint dicts (transport_id/host/port/sni/extras). "
                         "لو مش موجود، بيستخدم template.")
    args = ap.parse_args()

    if not args.sec.exists():
        sys.exit(f"ERR: private key مش موجود: {args.sec}\n"
                 f"شغّل generate-key.sh أولاً.")

    endpoints = load_endpoints(args.endpoints)

    now_ms = int(time.time() * 1000)
    envelope = {
        "endpoints": endpoints,
        "issued_at_ms": now_ms,
        "expires_at_ms": now_ms + args.ttl_hours * 3600 * 1000,
    }

    signed_bytes = canonical_json(envelope).encode("utf-8")
    sig = sign_ed25519(args.sec, signed_bytes)
    envelope["signature_b64"] = base64.standard_b64encode(sig).decode("ascii")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", encoding="utf-8") as f:
        json.dump(envelope, f, ensure_ascii=False, separators=(",", ":"))
        f.write("\n")

    print(f"✅ envelope موقّعة:")
    print(f"   ملف: {args.output}")
    print(f"   endpoints: {len(endpoints)}")
    print(f"   expires: {args.ttl_hours} hours = {args.ttl_hours // 24} days")
    print(f"   signature: {len(sig)} bytes")


if __name__ == "__main__":
    main()
