# -*- coding: utf-8 -*-
"""Generate a self-signed TLS certificate for the local lab executor bridge.

This is a lab control-plane certificate, NOT an official Afina signing key.
The phone pins its SHA-256 fingerprint; the private key stays outside Git.
"""
import argparse, datetime, hashlib, ipaddress, os
from pathlib import Path
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out-dir", required=True)
    ap.add_argument("--ip", action="append", default=[])
    ap.add_argument("--dns", action="append", default=[])
    args = ap.parse_args()
    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    subject = issuer = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Afina Lab Executor")])
    sans = [x509.DNSName(d) for d in (args.dns or ["localhost"])] + [x509.IPAddress(ipaddress.ip_address(ip)) for ip in args.ip]
    now = datetime.datetime.now(datetime.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(issuer)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(minutes=5)).not_valid_after(now + datetime.timedelta(days=30))
            .add_extension(x509.SubjectAlternativeName(sans), critical=False)
            .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
            .sign(key, hashes.SHA256()))
    cert_pem = cert.public_bytes(serialization.Encoding.PEM)
    (out / "cert.pem").write_bytes(cert_pem)
    (out / "key.pem").write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.TraditionalOpenSSL,
                                                    serialization.NoEncryption()))
    try:
        os.chmod(out / "key.pem", 0o600)
    except Exception:
        pass
    # Pin is the SHA-256 of the DER certificate (same bytes the TLS stack exposes in X509Certificate.encoded).
    pin = hashlib.sha256(cert.public_bytes(serialization.Encoding.DER)).hexdigest()
    print(pin)


if __name__ == "__main__":
    main()
