#!/usr/bin/env python3
"""make_apk.py BASE.apk libdrastic_arm64.so libdrastic_cpu.so OUT.apk

Copies BASE.apk without its old signature and adds the two arm64-v8a libraries
(stored uncompressed so the system can map them directly)."""
import sys, zipfile

base, arm64, cpu, out = sys.argv[1:5]
extra = [(p.rsplit("/", 1)[-1], p) for p in sys.argv[5:]]
with zipfile.ZipFile(base) as src, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as dst:
    for item in src.infolist():
        if item.filename.startswith("META-INF/") and item.filename.rsplit(".", 1)[-1].upper() in ("SF", "RSA", "DSA", "EC", "MF"):
            continue
        if item.filename.startswith("lib/arm64-v8a/"):
            continue
        data = src.read(item.filename)
        info = zipfile.ZipInfo(item.filename, item.date_time)
        info.compress_type = zipfile.ZIP_STORED if item.compress_type == zipfile.ZIP_STORED else zipfile.ZIP_DEFLATED
        info.external_attr = item.external_attr
        dst.writestr(info, data)
    for name, path in (("libdrastic_arm64.so", arm64), ("libdrastic_cpu.so", cpu), *extra):
        info = zipfile.ZipInfo("lib/arm64-v8a/" + name, (2026, 12, 13, 0, 0, 0))
        info.compress_type = zipfile.ZIP_STORED
        with open(path, "rb") as f:
            dst.writestr(info, f.read())
print("wrote", out)
