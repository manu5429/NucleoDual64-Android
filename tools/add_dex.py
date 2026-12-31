#!/usr/bin/env python3
"""add_dex.py IN.apk classes.dex OUT.apk  -> agrega el dex como el siguiente classesN.dex"""
import sys, re, zipfile
src, dex, out = sys.argv[1:4]
with zipfile.ZipFile(src) as z, zipfile.ZipFile(out, "w") as o:
    n = max([int(m.group(1) or 1) for m in (re.fullmatch(r"classes(\d*)\.dex", x) for x in z.namelist()) if m] or [1])
    for i in z.infolist():
        zi = zipfile.ZipInfo(i.filename, i.date_time)
        zi.compress_type = i.compress_type
        zi.external_attr = i.external_attr
        o.writestr(zi, z.read(i.filename))
    zi = zipfile.ZipInfo("classes%d.dex" % (n + 1), (2026, 12, 13, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_DEFLATED
    o.writestr(zi, open(dex, "rb").read())
