#!/usr/bin/env python3
"""make_apk32.py IN.apk OUT.apk

APK DE PRUEBA para 32 bits: igual que el normal pero sin lib/arm64-v8a ni la firma
anterior, asi Android usa las librerias armeabi-v7a (motor original)."""
import sys, zipfile

src_path, out_path = sys.argv[1:3]
with zipfile.ZipFile(src_path) as src:
    if not any(n.startswith("lib/armeabi-v7a/") for n in src.namelist()):
        sys.exit("ERROR: el APK base no trae lib/armeabi-v7a")
    with zipfile.ZipFile(out_path, "w") as dst:
        for item in src.infolist():
            name = item.filename
            if name.startswith("META-INF/") and name.rsplit(".", 1)[-1].upper() in ("SF", "RSA", "DSA", "EC", "MF"):
                continue
            if name.startswith("lib/arm64-v8a/"):
                continue
            info = zipfile.ZipInfo(name, item.date_time)
            info.compress_type = item.compress_type
            info.external_attr = item.external_attr
            dst.writestr(info, src.read(name))
print("wrote", out_path)
