#!/usr/bin/env bash
# build_base.sh <tu_apk_nuevo.apk> <salida.apk>
# Requisitos: java, apktool.jar (en ./apktool.jar), javac, dx
#   (Ubuntu: openjdk-17-jdk-headless dalvik-exchange libandroid-23-java)
# Genera la "base" que usa el workflow: tu APK + multijugador (clases + parches).
set -euo pipefail
APK="$1"; OUT="$2"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"

java -jar "${APKTOOL:-apktool.jar}" d -f -o "$WORK/dec" "$APK"
python3 "$HERE/patches/apply_patches.py" "$WORK/dec"

mkdir -p "$WORK/cls"
javac -source 8 -target 8 -cp /usr/share/java/com.android.android-23.jar \
      -d "$WORK/cls" "$HERE/java/Multiplayer.java"
java -cp /usr/share/java/com.android.dx.jar com.android.dx.command.Main \
      --dex --min-sdk-version=21 --output="$WORK/classes2.dex" "$WORK/cls"

java -jar "${APKTOOL:-apktool.jar}" b "$WORK/dec" -o "$WORK/base.apk"
python3 - "$WORK/base.apk" "$WORK/classes2.dex" "$OUT" <<'PY'
import sys, zipfile
src, dex, out = sys.argv[1:4]
with zipfile.ZipFile(src) as z, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as o:
    assert "classes2.dex" not in z.namelist(), "el APK ya tiene classes2.dex"
    for i in z.infolist():
        zi = zipfile.ZipInfo(i.filename, i.date_time)
        zi.compress_type = i.compress_type; zi.external_attr = i.external_attr
        o.writestr(zi, z.read(i.filename))
    zi = zipfile.ZipInfo("classes2.dex", (2026, 12, 13, 0, 0, 0)); zi.compress_type = zipfile.ZIP_DEFLATED
    o.writestr(zi, open(dex, "rb").read())
PY
echo "Base generada: $OUT  (copiala a base/DraStic_Personalizacion_v82.apk y sube el zip)"
