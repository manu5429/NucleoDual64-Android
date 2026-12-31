#!/usr/bin/env python3
"""apply_patches.py <carpeta decodificada con apktool>

Aplica a un APK decodificado (apktool d) los cambios de smali/manifest que
necesita el multijugador:
  1. Ajustes > "Multijugador/wifi" abre com.dsemu.drastic.Multiplayer.open()
     en vez del aviso de "sin soporte".
  2. DraSticEmuActivity.onResume agrega el icono de chat (Multiplayer.chat()).
  3. DraSticActivity.onResume (pantalla principal) agrega tambien el icono de chat.
  4. Marca 64 bits: nombre de la app, version y textos que decian 32 bits.
  5. DraSticJNI.<clinit>: las bases de 32 bits fuerzan libdrastic_compat; se quita el salto
     para que cargue libdrastic_arm64 segun el CPU (si no, "no pudo ser iniciado").
  6. Diagnostico de arranque: el aviso "no pudo ser iniciado" muestra el error nativo.
  7. Permisos ACCESS_WIFI_STATE y CHANGE_WIFI_MULTICAST_STATE (busqueda de salas).
  8. Ayuda > Instrucciones: secciones 9 (Multijugador local y WFC) 10 (Mas opciones, MAC, 2da instancia, Firmware/BIOS) y 11 (Pal Park y Poke Transfer) en todos los idiomas.
  9. Ayuda > Registro de cambios: version 2.7 separada y traducida por idioma (patches/changelog/).
 10. Ayuda > Preguntas frecuentes: preguntas nuevas al principio, en todos los idiomas (patches/faq/).
 11. Ayuda > Acerca de: seccion final que aclara que es una version modificada y quien hace la emulacion (patches/about/).
"""
import glob
import sys, os

root = sys.argv[1]

import re

p = os.path.join(root, "smali/com/dsemu/drastic/ui/Settings.smali")
s = open(p).read()
if "Multiplayer;->open" in s:
    print("Settings.smali: ya parchado")
else:
    # El aviso de "sin soporte multijugador" cambia entre versiones de la base:
    #   a) texto del recurso str_set_wifi_msg, o
    #   b) texto propio "...only available for the 64-bit version".
    use = -1
    pub = open(os.path.join(root, "res/values/public.xml")).read()
    m = re.search(r'name="str_set_wifi_msg"\s+id="(0x[0-9a-fA-F]+)"', pub) or \
        re.search(r'id="(0x[0-9a-fA-F]+)"\s+name="str_set_wifi_msg"', pub)
    if m:
        hits = [x.start() for x in re.finditer(r"const v\d+, " + m.group(1) + r"\b", s)]
        if len(hits) == 1:
            use = hits[0]
    if use < 0:
        key = "only available for the 64-bit version"
        if s.count(key) == 1:
            use = s.find(key)
    assert use >= 0, "no se encontro el aviso de multijugador sin soporte en Settings.smali"
    start = s.rfind("    new-instance p1, Landroid/app/AlertDialog$Builder;\n", 0, use)
    assert start >= 0 and re.search(r":cond_\d+\n$", s[:start]), "estructura inesperada antes del dialogo de wifi"
    patch = ("    invoke-static {p0}, Lcom/dsemu/drastic/Multiplayer;->open(Landroid/app/Activity;)V\n\n"
             "    return-void\n\n")
    open(p, "w").write(s[:start] + patch + s[start:])
    print("Settings.smali: parchado")

p = os.path.join(root, "smali/com/dsemu/drastic/DraSticEmuActivity.smali")
s = open(p).read()
old = "    invoke-static/range {p0 .. p0}, Lcom/dsemu/drastic/Stick;->attach(Landroid/app/Activity;)V\n"
new = old + "\n    invoke-static {p0}, Lcom/dsemu/drastic/Multiplayer;->chat(Landroid/app/Activity;)V\n"
if "Multiplayer;->chat" in s:
    print("DraSticEmuActivity.smali: ya parchado")
else:
    assert s.count(old) == 1, "no se encontro Stick.attach en DraSticEmuActivity.onResume"
    open(p, "w").write(s.replace(old, new))
    print("DraSticEmuActivity.smali: parchado")

p = os.path.join(root, "smali/com/dsemu/drastic/DraSticActivity.smali")
s = open(p).read()
if "Multiplayer;->chat" in s:
    print("DraSticActivity.smali: ya parchado")
else:
    ms = s.find(".method public onResume()V")
    assert ms >= 0, "no se encontro DraSticActivity.onResume"
    me = s.find(".end method", ms)
    sup = "    invoke-super {p0}, Landroid/app/Activity;->onResume()V\n"
    at = s.find(sup, ms, me)
    assert at >= 0, "no se encontro super.onResume() en DraSticActivity.onResume"
    at += len(sup)
    s = s[:at] + "\n    invoke-static {p0}, Lcom/dsemu/drastic/Multiplayer;->chat(Landroid/app/Activity;)V\n" + s[at:]
    open(p, "w").write(s)
    print("DraSticActivity.smali: parchado")

# ---- 64-bit branding (nombre de la app, version y textos) ----
def rebrand(rel, pairs):
    path = os.path.join(root, rel)
    if not os.path.exists(path):
        return
    text = open(path, encoding="utf-8").read()
    new = text
    for a, b in pairs:
        new = new.replace(a, b)
    if new != text:
        open(path, "w", encoding="utf-8").write(new)
        print(rel + ": marca 64 bits aplicada")
    else:
        print(rel + ": sin cambios (ya en 64 bits)")

bits = [("32bits", "64bits"), ("32Bits", "64Bits"), ("32 Bits", "64 Bits")]
rebrand("res/values/strings.xml", bits)                  # app_name "DraStic (64Bits)"
rebrand("res/values/strings.xml", [("DraStic (64Bits)", "DraStic+ (64Bits)")])  # nombre visible
rebrand("res/raw/help_changelog.txt", [("(32 Bits)", "(64 Bits)")])
rebrand("smali/com/dsemu/drastic/DraSticActivity.smali", bits)   # version en "Acerca de"
rebrand("apktool.yml", bits)                             # versionName

# ---- Numero de compilacion del APK: 122 (solo versionCode; el nombre de version no cambia) ----
#   Es independiente de la conectividad multijugador (SEEDLESS_APP_BUILD = 31 en CMakeLists.txt).
#   Subir APK_BUILD en cada APK nuevo (el versionCode debe ser mayor que el instalado para poder actualizar encima).
APK_BUILD = 122
# ---- Nombre de version en pantalla ----
#   APK / "Informacion de la aplicacion": 2.7.2-64bits
#   Pantalla principal del emulador y Ayuda: 2.7.2-64bits (unofficial_BETA)
VER_APK = "2.7.2-64bits (unofficial_BETA)"
VER_UI = "2.7.2-64bits (unofficial_BETA)"
import re as _re
def _sub(rel, pattern, repl, label):
    path = os.path.join(root, rel)
    t = open(path, encoding="utf-8").read()
    n, c = _re.subn(pattern, repl, t)
    assert c >= 1, "no se encontro " + label + " en " + rel
    if n != t:
        open(path, "w", encoding="utf-8").write(n)
        print(rel + ": " + label + " actualizado")
    else:
        print(rel + ": " + label + " ya estaba")
_sub("apktool.yml", r"versionName: .*", "versionName: " + VER_APK, "versionName")
_sub("apktool.yml", r"versionCode: .*", "versionCode: '" + str(APK_BUILD) + "'", "versionCode")
# Android 8.0 (API 26) como minimo para instalar
_sub("apktool.yml", r"minSdkVersion: .*", "minSdkVersion: '24'", "minSdkVersion")
_sub("smali/com/dsemu/drastic/DraSticActivity.smali",
     r'const-string v3, "2\.7[^"]*"', 'const-string v3, "' + VER_UI + '"', "version en pantalla del emulador")
_sub("smali/com/dsemu/drastic/ui/Help.smali",
     r"iget-object v2, p1, Landroid/content/pm/PackageInfo;->versionName:Ljava/lang/String;|const-string v2, \"2\.7[^\"]*\"",
     'const-string v2, "' + VER_UI + '"', "version en Ayuda")

# ---- Textos del DraStic original fijos en ingles: se traducen al vuelo con Multiplayer.trEn ----
def translate_fixed(root):
    en = set(["This user is using a legacy external directory %s which is no longer supported or accessible by DraStic. Please copy the contents of it to your current system DraStic/users/%s directory, and select 'Continue' when done to complete the migration. If you do not want to copy the data, select 'Continue' now to use the folder as-is.", 'DraStic can no access its system directory. It will be reset from %s to %s.', 'DraStic can no longer use an alternate system directory on KitKat. It will be reset from %s to %s.', 'Newly selected system directory is inaccessible; Using the old one;', 'Due to Android OS updates, your DraStic data dir is unavailable and must be reselected; Would you like to select this directory now, or use the default external?', 'Due to Android OS updates, your DraStic data dir is unavailable and must be reselected; Would you like to select this directory now, or use the default internal?', 'System folders are missing and could not be created!', 'Could not copy data into new system dir; Please restart the app;', 'DraStic needs the storage permission to use the default external system directory', 'DraStic requires storage permissions to use the default external system directory.', 'Please select "Internal" instead of "Scoped Storage" to use DraStic\'s internal data directory.', 'Sorry, the system directory cannot be changed on KitKat.', 'Sorry, scoped storage is not available on this device. Please ask your device manufacturer to implement Intent.ACTION_OPEN_DOCUMENT_TREE!', 'Sorry, scoped storage is not available on this device. Please ask your device manufacturer to implement Intent.ACTION_OPEN_DOCUMENT!', 'Too many games', 'Default External', 'Default Internal'] + ["Don't show again", 'Grant Permissions', 'Select External', 'Pick External', 'DraStic requires an external data folder; Please grant permissions or select an external folder', 'This directory is unusable as a system directory', "This directory doesn't look like a DraStic folder and isn't empty; Would you like to use this folder anyway, make a subfolder, or pick another folder?", 'System Migration', 'DraStic will now copy your system data files to your new system data folder.', 'Existing Files', 'The new system directory seems to contain DraStic data. Would you like to copy your old system files to it and overwrite the existing files, or keep them and use the folder as-is?', 'DraStic no longer has access to its data dir. Reselect it?', 'Unable to open shortcut', 'Please wait...', 'Initializing user dir...', 'Invalid cheat format', 'Create Folder', 'Folder name is empty!', 'Pick Directory', 'Open File', 'DraStic can use the bluetooth permission to list known device names', 'Bluetooth device names will not be available', 'Folder currently in use by running game. Please select another game or restart DraStic to remove it.', 'You have too many games folders! Please remove one before adding another!', 'DraStic needs the external storage permission to add game folder. Alternatively, you may select a scoped storage folder without this permission.', 'Shortcut pinning not supported', 'This folder no longer exists or DraStic no longer has permission to access it. Would you like to reselect it?', 'This folder is unusable on Android 10.0 and above. Please remove it and select another.', 'DraStic needs the external storage permission to access this game folder.', 'This folder no longer exists. Would you like to reselect it?', 'Remove path from list?', 'This directory is already added', 'This directory is unusable', 'This file is unusable', 'Storage permission not granted.', 'DraStic requires storage permissions to add an external directory.', 'Select New System Directory', 'The system directory is already external', 'The system directory is already internal', 'All buttons released. Back to normal.', 'Not possible: turn off first '])
    classes = ("DraSticActivity", "DraSticEmuActivity", "AutoHold", "AddUser", "CheatEditor", "FilePicker",
               "KeyNamer", "RomSelector", "Settings", "c", "d")
    total = 0
    for dirpath, _, names in os.walk(root):
        if "dsemu" not in dirpath:
            continue
        for name in names:
            if not name.endswith(".smali") or name[:-6].split("$")[0] not in classes:
                continue
            path = os.path.join(dirpath, name)
            out, n = [], 0
            src = open(path, encoding="utf-8").read().split("\n")
            for i, line in enumerate(src):
                out.append(line)
                m = _re.match(r'\s*const-string(?:/jumbo)? ([vp]\d+), "(.*)"$', line)
                if (m and m.group(2).replace("\\'", "'").replace('\\"', '"') in en
                        and (not m.group(2).startswith("Default ") or "Button(" in "\n".join(src[i + 1:i + 8]))):
                    r = m.group(1)
                    out += ["", "    invoke-static/range {%s .. %s}, Lcom/dsemu/drastic/Multiplayer;->trEn(Ljava/lang/String;)Ljava/lang/String;" % (r, r),
                            "", "    move-result-object %s" % r]
                    n += 1
            if n:
                open(path, "w", encoding="utf-8").write("\n".join(out))
                total += n
    print("textos fijos traducidos:", total)

translate_fixed(root)

# ---- Logs apagados: sin aviso de "La app se cerro de forma inesperada" (CrashInfo.show) ----
# Ese aviso ofrece guardar drastic_informe.bin; con los logs apagados no se muestra. Para reactivarlo,
# poner SHOW_CRASH_INFO = True.
SHOW_CRASH_INFO = False
_ci = os.path.join(root, "smali/com/dsemu/drastic/ui/CrashInfo.smali")
_t = open(_ci, encoding="utf-8").read()
_head = ".method public static show(Landroid/content/Context;)V\n    .locals 12\n\n"
_off = _head + "    return-void\n\n"
if not SHOW_CRASH_INFO:
    if _off in _t:
        print("CrashInfo.smali: aviso ya desactivado")
    else:
        assert _t.count(_head) == 1, "no se encontro CrashInfo.show"
        open(_ci, "w", encoding="utf-8").write(_t.replace(_head, _off, 1))
        print("CrashInfo.smali: aviso de cierre inesperado desactivado")

# ---- engine selection: the 32-bit base forces libdrastic_compat in DraSticJNI.<clinit> ----
p = os.path.join(root, "smali/com/dsemu/drastic/DraSticJNI.smali")
s = open(p).read()
force = ("    sput v1, Lcom/dsemu/drastic/DraSticJNI;->JniCpuType:I\n\n"
         "    goto :goto_1\n\n    nop\n\n")
if force in s:
    # 32 bits con NEON devuelve tipo 0, que sin salto no carga ningun motor: se manda a compat.
    s = s.replace(force, "    sput v1, Lcom/dsemu/drastic/DraSticJNI;->JniCpuType:I\n\n"
                          "    if-eqz v1, :goto_1\n\n")
    open(p, "w").write(s)
    print("DraSticJNI.smali: se quito el salto que forzaba libdrastic_compat")
else:
    print("DraSticJNI.smali: seleccion de motor ya correcta")

# ---- startup diagnostics (shows why the native libraries failed to load) ----
p = os.path.join(root, "smali/com/dsemu/drastic/DraSticJNI.smali")
s = open(p).read()
if "Multiplayer;->jniFailed" in s:
    print("DraSticJNI.smali: ya parchado")
else:
    old = "    :catch_0\n    sput-boolean v0, Lcom/dsemu/drastic/DraSticJNI;->JniStartupError:Z\n"
    new = ("    :catch_0\n    move-exception v1\n\n"
           "    sput-boolean v0, Lcom/dsemu/drastic/DraSticJNI;->JniStartupError:Z\n\n"
           "    invoke-static {v1}, Lcom/dsemu/drastic/Multiplayer;->jniFailed(Ljava/lang/Throwable;)V\n")
    assert s.count(old) == 1, "no se encontro el catch de DraSticJNI.<clinit>"
    open(p, "w").write(s.replace(old, new))
    print("DraSticJNI.smali: parchado")

p = os.path.join(root, "smali/com/dsemu/drastic/DraSticActivity.smali")
s = open(p).read()
if "Multiplayer;->jniMessage" in s:
    print("DraSticActivity.smali (diagnostico): ya parchado")
else:
    pub = open(os.path.join(root, "res/values/public.xml")).read()
    m = re.search(r'name="str_err_jniload"\s+id="(0x[0-9a-fA-F]+)"', pub) or \
        re.search(r'id="(0x[0-9a-fA-F]+)"\s+name="str_err_jniload"', pub)
    assert m, "no se encontro str_err_jniload"
    pat = re.compile(r"(    const v(\d+), " + m.group(1) + r"\n\n"
                     r"    invoke-virtual \{v(\d+), v\2\}, Landroid/content/res/Resources;->getString\(I\)Ljava/lang/String;\n\n"
                     r"    move-result-object v(\d+)\n)")
    found = pat.findall(s)
    assert len(found) == 1, "no se encontro el dialogo str_err_jniload en DraSticActivity.smali"
    reg = found[0][3]
    def add_call(mo):
        return mo.group(1) + ("\n    invoke-static {v%s}, Lcom/dsemu/drastic/Multiplayer;->jniMessage(Ljava/lang/String;)Ljava/lang/String;\n\n"
                              "    move-result-object v%s\n") % (reg, reg)
    open(p, "w").write(pat.sub(add_call, s, count=1))
    print("DraSticActivity.smali (diagnostico): parchado")

p = os.path.join(root, "AndroidManifest.xml")
s = open(p).read()
anchor = '    <uses-permission android:name="android.permission.INTERNET"/>\n'
if "CHANGE_WIFI_MULTICAST_STATE" in s:
    print("AndroidManifest.xml: ya parchado")
else:
    assert anchor in s, "no se encontro el permiso INTERNET en el manifest"
    s = s.replace(anchor, anchor +
        '    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE"/>\n'
        '    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE"/>\n'
        + ('' if 'android.permission.WAKE_LOCK"' in s else '    <uses-permission android:name="android.permission.WAKE_LOCK"/>\n'), 1)
    open(p, "w").write(s)
    print("AndroidManifest.xml: parchado")

# ---- servicio en primer plano: la conexion sigue al minimizar (java/KeepAlive.java) ----
s = open(p).read()
if "com.dsemu.drastic.KeepAlive" in s:
    print("AndroidManifest.xml (servicio): ya parchado")
else:
    for perm in ("FOREGROUND_SERVICE", "FOREGROUND_SERVICE_SPECIAL_USE", "POST_NOTIFICATIONS", "ACTIVITY_RECOGNITION"):
        if 'android.permission.%s"' % perm not in s:
            s = s.replace(anchor, anchor + '    <uses-permission android:name="android.permission.%s"/>\n' % perm, 1)
    services = ""
    for name, extra in (("KeepAlive", ""), ("KeepAlive2", ' android:process=":b"')):
        services += ('        <service android:name="com.dsemu.drastic.%s" android:exported="false"'
                     ' android:foregroundServiceType="specialUse"%s>\n'
                     '            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"'
                     ' android:value="keeps an open game or multiplayer connection"/>\n'
                     '        </service>\n') % (name, extra)
    assert s.count("</application>") == 1, "no se encontro </application>"
    s = s.replace("</application>", services + "    </application>")
    open(p, "w").write(s)
    print("AndroidManifest.xml (servicio): parchado")

# ---- chat en todas las pantallas ----
p = os.path.join(root, "smali/com/dsemu/drastic/DraSticApplication.smali")
s = open(p).read()
if "Multiplayer;->init" not in s:
    old = "    invoke-super {p0}, Landroid/app/Application;->onCreate()V\n"
    assert s.count(old) == 1, "no se encontro DraSticApplication.onCreate"
    s = s.replace(old, old + "\n    invoke-static {p0}, Lcom/dsemu/drastic/Multiplayer;->init(Landroid/app/Application;)V\n")
    open(p, "w").write(s)
    print("DraSticApplication.smali: parchado")

# ---- diseno moderno (claro y oscuro) ----
def recolor(rel, colors):
    path = os.path.join(root, rel)
    text = open(path, encoding="utf-8").read()
    for name, value in colors.items():
        text = re.sub('(<color name="%s">)[^<]*<' % name, lambda m: m.group(1) + value + "<", text)
    open(path, "w", encoding="utf-8").write(text)

recolor("res/values/colors.xml", {"listbgnorm": "#fff5f6fc", "normalbg": "#fff5f6fc", "menu_bg_center": "#fff5f6fc",
        "menu_bg_detail": "#ffffffff", "menu_game_bg": "#ffeef0f9", "separator_vertical": "#ffe3e6f2"})
recolor("res/values-night/colors.xml", {"listbgnorm": "#ff11141c", "normalbg": "#ff11141c", "menu_bg_center": "#ff11141c",
        "layoutbg": "#ff11141c", "menu_bg_detail": "#ff1a1e29", "menu_game_bg": "#ff1a1e29", "listbgcol": "#ff1a1e29",
        "menu_bg_header": "#ff1a1e29", "separator_vertical": "#ff2a3042"})
for rel in ("res/drawable/btn_bg.xml", "res/drawable-v21/btn_bg.xml"):
    path = os.path.join(root, rel)
    text = open(path).read().replace('android:radius="10.0dip"', 'android:radius="18.0dip"')
    open(path, "w").write(text)
print("diseno: colores y botones actualizados")

# ---- segunda instancia: copia de las pantallas del emulador en otro proceso (:b) ----
# El core nativo es un singleton por proceso, asi que una segunda partida necesita su propio
# proceso. Android fija el proceso por componente, por eso se duplican las activities (y las clases
# que las usan) con sufijo "B" y se declaran con android:process=":b".
def clone_second_instance(root):
    man_path = os.path.join(root, "AndroidManifest.xml")
    man = open(man_path, encoding="utf-8").read()
    if "com.dsemu.drastic.DraSticActivityB" in man:
        print("segunda instancia: ya parchada")
        return
    sroot = os.path.join(root, "smali")
    files = {}
    for dp, _, fs in os.walk(sroot):
        for f in fs:
            if f.endswith(".smali"):
                p = os.path.join(dp, f)
                files[p] = open(p, encoding="utf-8").read()
    cls = {p[len(sroot) + 1:-6]: p for p in files}
    groups = {}
    for n in cls:
        groups.setdefault(n.split("$")[0], set()).add(n)

    tags = list(re.finditer(r"<activity\b([^>]*?)(/?)>", man))
    acts = []
    for t in tags:
        m = re.search(r'android:name="([^"]+)"', t.group(1))
        acts.append(m.group(1).replace(".", "/"))
    others = set(x.replace(".", "/") for x in re.findall(
        r'<(?:application|provider|service|receiver)\b[^>]*?android:name="([^"]+)"', man))
    exclude = set(others) | {"com/dsemu/drastic/DraSticJNI", "com/dsemu/drastic/DraSticApplication",
                             "com/dsemu/drastic/PhoenixActivity", "com/dsemu/drastic/DraSticDataProvider"}
    exclude |= set(n for n in groups if n.startswith("com/dsemu/drastic/Multiplayer"))
    S = set(a for a in acts if a not in exclude)
    assert "com/dsemu/drastic/DraSticActivity" in S and "com/dsemu/drastic/DraSticEmuActivity" in S

    refs = {n: set(re.findall(r"L([\w/$]+);", files[p])) for n, p in cls.items()}
    changed = True
    while changed:
        changed = False
        members = set(m for o in S for m in groups.get(o, ()))
        for o, ms in groups.items():
            if o in S or o in exclude:
                continue
            if any(refs[m] & members for m in ms):
                S.add(o)
                changed = True
    for o in S:
        for m in groups.get(o, ()):
            assert " native " not in files[cls[m]], "clase con nativos en la segunda instancia: " + m

    rx = re.compile(r"L(" + "|".join(sorted((re.escape(o) for o in S), key=len, reverse=True)) + r")(?=[;$])")
    dotted = dict((o.replace("/", "."), o.replace("/", ".") + "B") for o in S)

    # layouts que nombran vistas copiadas (por ejemplo la vista del juego)
    pub_path = os.path.join(root, "res/values/public.xml")
    pub = open(pub_path, encoding="utf-8").read()
    lay_ids = [int(x, 16) for x in re.findall(r'<public type="layout" name="[^"]+" id="(0x[0-9a-fA-F]+)"', pub)]
    next_id = max(lay_ids) + 1
    id_map = {}
    new_pub = ""
    for dp, _, fs in os.walk(os.path.join(root, "res")):
        if not os.path.basename(dp).startswith("layout"):
            continue
        for f in sorted(fs):
            lp = os.path.join(dp, f)
            text = open(lp, encoding="utf-8").read()
            new = text
            for d, nd in dotted.items():
                new = re.sub(r"(?<=[<\"])" + re.escape(d) + r"(?=[\s>/\"])", nd, new)
            if new == text:
                continue
            base = f[:-4]
            open(os.path.join(dp, base + "_b.xml"), "w", encoding="utf-8").write(new)
            m = re.search(r'<public type="layout" name="' + re.escape(base) + r'" id="(0x[0-9a-fA-F]+)"', pub)
            assert m, "layout sin id publico: " + base
            if m.group(1) not in id_map:
                id_map[m.group(1)] = "0x%08x" % next_id
                new_pub += '    <public type="layout" name="%s_b" id="0x%08x" />\n' % (base, next_id)
                next_id += 1
    if new_pub:
        pub = pub.replace("</resources>", new_pub + "</resources>")
        open(pub_path, "w", encoding="utf-8").write(pub)

    def convert(text):
        text = rx.sub(lambda m: "L" + m.group(1) + "B", text)
        for d, nd in dotted.items():
            text = text.replace('"' + d + '"', '"' + nd + '"')
        for old, new in id_map.items():
            text = re.sub(r"\b" + old + r"\b", new, text)
        return text

    count = 0
    for o in S:
        for m in groups.get(o, ()):
            p = cls[m]
            new_name = o + "B" + m[len(o):]
            np_ = os.path.join(sroot, new_name + ".smali")
            os.makedirs(os.path.dirname(np_), exist_ok=True)
            open(np_, "w", encoding="utf-8").write(convert(files[p]))
            count += 1

    entries = ""
    for t, a in zip(tags, acts):
        if a not in S:
            continue
        attrs = t.group(1)
        attrs = re.sub(r'\s*android:(name|exported|process|taskAffinity|label)="[^"]*"', "", attrs)
        attrs = re.sub(r"\s+", " ", attrs).strip()
        label = ' android:label="DraStic+ 2"' if a == "com/dsemu/drastic/DraSticActivity" else ""
        entries += ('        <activity %s android:exported="false"%s android:name="%sB" '
                    'android:process=":b" android:taskAffinity="com.dsemu.drastic.b" />\n'
                    % (attrs, label, a.replace("/", ".")))
    man = man.replace("    </application>", entries + "    </application>", 1)
    assert entries and "DraSticActivityB" in man
    open(man_path, "w", encoding="utf-8").write(man)
    print("segunda instancia: %d clases copiadas, %d layouts" % (count, len(id_map)))

# ---- arrancar firmware: DraSticEmuActivity pasa la ruta del juego a startGame; Multiplayer.firmwarePath()
#      le dice al core (nativeFirmwareBoot) si este juego debe arrancar desde el firmware del DS (con su cartucho) ----
for name in ("DraSticEmuActivity.smali", "DraSticEmuActivityB.smali"):
    p = os.path.join(root, "smali/com/dsemu/drastic", name)
    if not os.path.exists(p):
        continue
    s = open(p).read()
    if "Multiplayer;->firmwarePath" in s:
        print(name + " (firmware): ya parchado")
        continue
    pat = re.compile(r"(->w\(Landroid/content/Context;\)Ljava/lang/String;\n\n    move-result-object v2\n)"
                     r"(\n    iget v3, p0, Lcom/dsemu/drastic/DraSticEmuActivity(?:B)?;->o:I\n)")
    assert len(pat.findall(s)) == 2, "no se encontraron los 2 startGame en " + name
    s = pat.sub(lambda m: m.group(1) + "\n    invoke-static {v2}, Lcom/dsemu/drastic/Multiplayer;->firmwarePath(Ljava/lang/String;)Ljava/lang/String;\n\n"
                "    move-result-object v2\n" + m.group(2), s)
    open(p, "w").write(s)
    print(name + " (firmware): parchado")

# ---- "Continuar" despues de jugar en WFC: Multiplayer.continueSlot() cambia el estado que se le pide a startGame,
#      y noteGame() anota el juego que entra por "Cargar nuevo juego" ----
for name in ("DraSticEmuActivity.smali", "DraSticEmuActivityB.smali"):
    p = os.path.join(root, "smali/com/dsemu/drastic", name)
    if not os.path.exists(p):
        continue
    s = open(p).read()
    if "Multiplayer;->continueSlot" in s:
        continue
    s, n = re.subn(r"(\n    iget v3, p0, Lcom/dsemu/drastic/DraSticEmuActivity(?:B)?;->o:I\n)",
                   r"\1\n    invoke-static {v3}, Lcom/dsemu/drastic/Multiplayer;->continueSlot(I)I\n\n    move-result v3\n", s)
    assert n == 2, "no se encontraron los 2 startGame (continuar) en " + name
    open(p, "w").write(s)
    print(name + " (continuar): parchado")

hits = 0
for p in glob.glob(os.path.join(root, "smali*/**/*.smali"), recursive=True):
    s = open(p).read()
    if "Multiplayer;->noteGame" in s or os.path.basename(p).startswith("Multiplayer"):
        continue
    s, n = re.subn(r"\n    (invoke-static(?:/range)? \{([vp]\d+)[^}]*\}, Lcom/dsemu/drastic/DraSticJNI;->insertGame\()",
                   r"\n    invoke-static/range {\2 .. \2}, Lcom/dsemu/drastic/Multiplayer;->noteGame(Ljava/lang/String;)V\n\n    \1", s)
    if n:
        open(p, "w").write(s)
        hits += n
print("noteGame: %d llamadas" % hits)

# ---- "Nueva partida" > 3 puntos > "Mas opciones" (CoverAll.menu): item "Usar Firmware y Bios: SI / NO" ----
p = os.path.join(root, "smali/com/dsemu/drastic/ui/CoverAll.smali")
s = open(p).read()
if "Multiplayer;->firmwareMenuText" in s:
    print("CoverAll (firmware): ya parchado")
else:
    old = "    const/4 v1, 0x3\n\n    new-array v1, v1, [Ljava/lang/CharSequence;"
    assert s.count(old) == 1, "CoverAll.menu: no se encontro el arreglo de opciones"
    s = s.replace(old, "    const/4 v1, 0x4\n\n    new-array v1, v1, [Ljava/lang/CharSequence;")
    old = "    const/4 v3, 0x2\n\n    aput-object v2, v1, v3\n"
    assert s.count(old) == 1, "CoverAll.menu: no se encontro la tercera opcion"
    s = s.replace(old, old + "\n    invoke-static {}, Lcom/dsemu/drastic/Multiplayer;->firmwareMenuText()Ljava/lang/String;\n\n"
                  "    move-result-object v2\n\n    const/4 v3, 0x3\n\n    aput-object v2, v1, v3\n")
    open(p, "w").write(s)
    print("CoverAll (firmware): parchado")
p = os.path.join(root, "smali/com/dsemu/drastic/ui/CoverAll$M.smali")
s = open(p).read()
if "Multiplayer;->firmwareMenuClick" not in s:
    old = "    if-nez p2, :cond_0\n"
    assert s.count(old) == 1, "CoverAll$M.onClick: no se encontro el if"
    s = s.replace(old, "    const/4 v1, 0x3\n\n    if-ne p2, v1, :cond_fw\n\n"
                  "    invoke-static {v0}, Lcom/dsemu/drastic/Multiplayer;->firmwareMenuClick(Landroid/app/Activity;)V\n\n"
                  "    return-void\n\n    :cond_fw\n" + old)
    open(p, "w").write(s)
    print("CoverAll$M (firmware): parchado")

# ---- instancia 2: al cerrar un juego la app mata su proceso (el core es un singleton); en la instancia 2
#      Multiplayer.beforeExit() la vuelve a abrir como instancia 2 en vez de dejarla cerrada ----
import glob
exit_files = sorted(glob.glob(os.path.join(root, "smali/com/dsemu/drastic/ExitFlag*.smali")))
assert exit_files, "no se encontro ExitFlag.smali"
for p in exit_files:
    s = open(p).read()
    if "Multiplayer;->beforeExit" in s:
        print(os.path.basename(p) + ": ya parchado")
        continue
    old = ".method public run()V\n    .locals 1\n\n"
    assert s.count(old) == 1, "no se encontro ExitFlag.run()"
    open(p, "w").write(s.replace(old, old + "    invoke-static {}, Lcom/dsemu/drastic/Multiplayer;->beforeExit()V\n\n"))
    print(os.path.basename(p) + ": parchado")

# ---- instancia 2: "Cerrar juego y volver al menu principal" llama a ThemedActivity.restartApp(), que abre el
#      lanzador de la app (el menu de la instancia 1, con CLEAR_TASK) y mata este proceso: desde la instancia 2
#      cerraba tambien la 1. Multiplayer.restartSecond() la reinicia como instancia 2 y no toca la 1. ----
th = os.path.join(root, "smali/com/dsemu/drastic/ThemedActivity.smali")
s = open(th).read()
if "Multiplayer;->restartSecond" in s:
    print("ThemedActivity.restartApp: ya parchado")
else:
    old = ".method public static restartApp(Landroid/app/Activity;)V\n    .locals 4\n\n"
    assert s.count(old) == 1, "no se encontro ThemedActivity.restartApp()"
    hook = ("    invoke-static {p0}, Lcom/dsemu/drastic/Multiplayer;->restartSecond(Landroid/app/Activity;)Z\n\n"
            "    move-result v0\n\n"
            "    if-eqz v0, :mp_go\n\n"
            "    return-void\n\n"
            "    :mp_go\n\n")
    open(th, "w").write(s.replace(old, old + hook))
    print("ThemedActivity.restartApp: parchado")

# ---- estados guardados: la rueda de botones (menu circular) llama directo a DraSticGlView.a()/p() (cargar/guardar
#      con selector de slot) y l()/m() (carga/guardado rapido), sin pasar por los menus. Multiplayer.stateBlocked()
#      avisa con un mensaje y devuelve true mientras el juego use WFC online o haya una sala Wi-Fi. ----
p = os.path.join(root, "smali/com/dsemu/drastic/DraSticGlView.smali")
s = open(p).read()
if "Multiplayer;->stateBlocked" in s:
    print("DraSticGlView.smali (estados): ya parchado")
else:
    guard = ("    iget-object v0, p0, Lcom/dsemu/drastic/DraSticGlView;->f:Landroid/content/Context;\n\n"
             "    invoke-static {v0}, Lcom/dsemu/drastic/Multiplayer;->stateBlocked(Landroid/content/Context;)Z\n\n"
             "    move-result v0\n\n"
             "    if-eqz v0, :mp_state_ok\n\n"
             "    return-void\n\n"
             "    :mp_state_ok\n\n")
    # a() y p(): primero cierran la rueda (o()), y despues se comprueba el bloqueo
    for name in ("a", "p"):
        old = (".method public %s()V\n    .locals 3\n\n"
               "    invoke-virtual {p0}, Lcom/dsemu/drastic/DraSticGlView;->o()V\n\n") % name
        assert s.count(old) == 1, "no se encontro DraSticGlView.%s()" % name
        s = s.replace(old, old + guard)
    # l() y m(): se comprueba al principio (v0 aun no se usa)
    for name, loc in (("l", 3), ("m", 2)):
        old = ".method public %s()V\n    .locals %d\n\n" % (name, loc)
        assert s.count(old) == 1, "no se encontro DraSticGlView.%s()" % name
        s = s.replace(old, old + guard)
    open(p, "w").write(s)
    print("DraSticGlView.smali (estados): parchado")


# ---- instancia 2: f0.h.w() (carga de ajustes) vuelve a poner el perfil de las preferencias cada vez que arranca o
#      vuelve una pantalla; un guardado importado en ese momento caia en la carpeta equivocada. Ahora el perfil
#      pasa por Multiplayer.profileGuard() (instancia 2 = siempre su carpeta). Antes de clone_second_instance. ----
_fh = os.path.join(root, "smali/f0/h.smali")
_t = open(_fh, encoding="utf-8").read()
if "Multiplayer;->profileGuard" in _t:
    print("f0/h.smali: profileGuard ya estaba")
else:
    _m = re.search(r"(\.method public static w\(Landroid/content/Context;\)V.*?"
                   r"invoke-static \{p0\}, Lf0/h;->r\(Landroid/content/Context;\)Ljava/lang/String;\n\n"
                   r"    move-result-object v0\n)(\n    sput-object v0, Lf0/h;->h:Ljava/lang/String;)", _t, re.S)
    assert _m, "no se encontro f0.h.w()"
    _t = (_t[:_m.end(1)]
          + "\n    invoke-static {v0}, Lcom/dsemu/drastic/Multiplayer;->profileGuard(Ljava/lang/String;)Ljava/lang/String;\n\n"
          + "    move-result-object v0\n" + _t[_m.start(2):])
    open(_fh, "w", encoding="utf-8").write(_t)
    print("f0/h.smali: perfil de la instancia 2 protegido en w()")

# ---- instancia 2: ajustes propios. Todas las llamadas a Context.getSharedPreferences pasan por
#      Multiplayer.prefs(): la instancia 1 recibe lo de siempre y la instancia 2 su propio archivo (nombre + "_i2").
#      Debe ir antes de clone_second_instance para que las copias "B" tambien lo lleven. ----
gsp = re.compile(r"invoke-virtual \{([^}.]*)\}, Landroid/(?:content/Context|app/Activity);->getSharedPreferences"
                 r"\(Ljava/lang/String;I\)Landroid/content/SharedPreferences;")
gsp_new = (r"invoke-static {\1}, Lcom/dsemu/drastic/Multiplayer;->prefs"
           r"(Landroid/content/Context;Ljava/lang/String;I)Landroid/content/SharedPreferences;")
gsp_count = 0
for dp, _, fs in os.walk(os.path.join(root, "smali")):
    for f in fs:
        if not f.endswith(".smali"):
            continue
        sp_ = os.path.join(dp, f)
        t = open(sp_, encoding="utf-8").read()
        if "getSharedPreferences" not in t:
            continue
        t2, n = gsp.subn(gsp_new, t)
        if n:
            open(sp_, "w", encoding="utf-8").write(t2)
            gsp_count += n
print("ajustes de la instancia 2: %d llamadas a getSharedPreferences redirigidas" % gsp_count)

# ---- Settings.onCreate: si la pantalla de ajustes se abre sola en el proceso de la instancia 2 hay que cargar antes
#      los ajustes (Multiplayer.prepareSettings) ----
p = os.path.join(root, "smali/com/dsemu/drastic/ui/Settings.smali")
s = open(p, encoding="utf-8").read()
if "Multiplayer;->prepareSettings" in s:
    print("Settings.onCreate: ya parchado")
else:
    old = (".method public onCreate(Landroid/os/Bundle;)V\n    .locals 9\n\n"
           "    invoke-super {p0, p1}, Landroid/app/Activity;->onCreate(Landroid/os/Bundle;)V\n")
    assert s.count(old) == 1, "no se encontro Settings.onCreate"
    open(p, "w", encoding="utf-8").write(s.replace(old, old + "\n    invoke-static {p0}, Lcom/dsemu/drastic/Multiplayer;->prepareSettings(Landroid/app/Activity;)V\n"))
    print("Settings.onCreate: parchado")

# ---- lista de usuarios (boton de usuario de la pantalla principal): tocar \"instancia2\" abre su menu
#      (configurar / borrar) y una pulsacion larga en otro usuario ofrece borrarlo ----
p = os.path.join(root, "smali/com/dsemu/drastic/DraSticActivity$c.smali")
s = open(p, encoding="utf-8").read()
if "Multiplayer;->userList" in s:
    print("DraSticActivity$c (lista de usuarios): ya parchado")
else:
    old = ("    invoke-virtual {v2, v3}, Landroid/widget/AdapterView;->setOnItemClickListener(Landroid/widget/AdapterView$OnItemClickListener;)V\n\n"
           "    invoke-virtual {p1}, Landroid/app/Dialog;->show()V\n")
    assert s.count(old) == 1, "no se encontro el dialogo de la lista de usuarios"
    new = old.replace("    invoke-virtual {p1}, Landroid/app/Dialog;->show()V\n",
                      "    invoke-static {v2, p1, v0}, Lcom/dsemu/drastic/Multiplayer;->userList(Landroid/widget/ListView;Landroid/app/AlertDialog;[Ljava/lang/Object;)V\n\n"
                      "    invoke-virtual {p1}, Landroid/app/Dialog;->show()V\n")
    open(p, "w", encoding="utf-8").write(s.replace(old, new))
    print("DraSticActivity$c (lista de usuarios): parchado")

# ---- Ayuda > Instrucciones: secciones nuevas (texto simple, un archivo por idioma) ----
#   9.  Multijugador local y WFC                       -> patches/help_multiplayer/<idioma>.txt
#   10. Mas opciones, MAC, 2da instancia, Firmware/BIOS -> patches/help_multiplayer/<idioma>_10.txt
#   11. Pasar Pokemon (Pal Park y Poke Transfer)         -> patches/help_multiplayer/<idioma>_11.txt
# Se agregan al final de res/raw*/drastic_readme.txt; el indice de la pantalla de Ayuda se arma solo con las lineas <t1>.
# Para it/fr/ja/pt-BR la base no trae manual propio (usa el ingles), asi que se crea raw-xx = patches/manual/<idioma>.txt
# (secciones 1 a 8 traducidas) + las secciones en ese idioma. En chino el manual de la base solo llega al punto 4: complete_manual() agrega lo que le falta.
def complete_manual(root):
    # Chino: entradas que faltaban en los puntos 1-4 y puntos 5-8. Espanol y aleman: una frase suelta en ingles.
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "manual")
    def read(p):
        return open(p, encoding="utf-8").read()
    def write(p, s):
        open(p, "w", encoding="utf-8", newline="\n").write(s)
    for folder, en, tr in (
            ("raw-es", "Enable this to get a prompt each time you want to load a savestate.",
             "Activa esta opción para que se pida confirmación cada vez que quieras cargar un estado guardado."),
            ("raw-de", "Select the mapping you want to change here, and then press one of the buttons described below to edit the mapping.",
             "Wähle hier die Belegung aus, die du ändern möchtest, und drücke dann eine der unten beschriebenen Schaltflächen, um sie zu bearbeiten.")):
        p = os.path.join(root, "res", folder, "drastic_readme.txt")
        if os.path.exists(p):
            write(p, read(p).replace(en, tr))
    p = os.path.join(root, "res/raw-zh/drastic_readme.txt")
    if not os.path.exists(p):
        return
    s = read(p)
    extra = read(os.path.join(here, "zh.txt")).strip("\n")
    if extra.split("\n", 1)[0] in s:
        return
    for block in read(os.path.join(here, "zh_faltan.txt")).split("@@ ")[1:]:
        anchor, text = block.split("\n", 1)
        m = re.search("^" + re.escape(anchor), s, re.M)
        if not m:
            print("AVISO manual chino: no se encontro " + anchor)
            continue
        s = s[:m.start()] + text.strip("\n") + "\n\n" + s[m.start():]
    write(p, s.rstrip() + "\n\n\n" + extra + "\n")
    print("Ayuda (raw-zh): completados los puntos 1 a 8")

def add_help_multiplayer(root):
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "help_multiplayer")
    def sec(lang, suffix):
        return open(os.path.join(here, lang + suffix + ".txt"), encoding="utf-8").read().strip("\n") + "\n"
    default = os.path.join(root, "res/raw/drastic_readme.txt")
    if not os.path.exists(default):
        print("Ayuda: no hay res/raw/drastic_readme.txt, se omiten las secciones nuevas")
        return
    original = open(default, encoding="utf-8").read()
    en_title = sec("en", "").split("\n", 1)[0]
    if en_title in original:   # ya parchado: la base de it/fr/ja se toma sin las secciones en ingles
        original = original[:original.index(en_title)]
    for folder, lang in (("raw", "en"), ("raw-es", "es"), ("raw-de", "de"), ("raw-zh", "zh"),
                         ("raw-it", "it"), ("raw-fr", "fr"), ("raw-ja", "ja"), ("raw-pt", "pt")):
        d = os.path.join(root, "res", folder)
        f = os.path.join(d, "drastic_readme.txt")
        for suffix in ("", "_10", "_11"):
            text = sec(lang, suffix)
            title = text.split("\n", 1)[0]
            if os.path.exists(f):
                base = open(f, encoding="utf-8").read()
            elif folder in ("raw-it", "raw-fr", "raw-ja", "raw-pt"):
                # secciones 1 a 8 traducidas (patches/manual/<idioma>.txt); si faltara, el manual en ingles
                tr = os.path.join(here, "..", "manual", lang + ".txt")
                base = open(tr, encoding="utf-8").read() if os.path.exists(tr) else original
                os.makedirs(d, exist_ok=True)
            else:
                print("Ayuda (" + folder + "): sin manual, se omite")
                break
            if title in base:
                print("Ayuda (" + folder + "): " + title + " ya agregada")
                continue
            open(f, "w", encoding="utf-8", newline="\n").write(base.rstrip() + "\n\n\n" + text)
            print("Ayuda (" + folder + "): agregada " + title)

# ---- Ayuda > Registro de cambios: la entrada "Version 2.7" viene mezclada (ingles + espanol) en res/raw/help_changelog.txt.
#      Se separa por idioma (patches/changelog/<idioma>.txt) y se escribe en res/raw*/help_changelog.txt; el historial
#      oficial anterior (Version 2.6.0.4a y anteriores) queda igual: en ingles, o el propio de zh. ----
def add_changelog(root):
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "changelog")
    def history(path):
        t = open(path, encoding="utf-8").read()
        for m in re.finditer(r"^<b>Version (\S+)", t, re.M):
            if not m.group(1).startswith("2.7"):
                return t[m.start():]
        return ""
    en_path = os.path.join(root, "res/raw/help_changelog.txt")
    if not os.path.exists(en_path):
        print("Changelog: no hay res/raw/help_changelog.txt, se omite")
        return
    en_hist = history(en_path)
    for folder, lang in (("raw", "en"), ("raw-es", "es"), ("raw-de", "de"), ("raw-zh", "zh"),
                         ("raw-it", "it"), ("raw-fr", "fr"), ("raw-ja", "ja"), ("raw-pt", "pt")):
        d = os.path.join(root, "res", folder)
        f = os.path.join(d, "help_changelog.txt")
        hist = history(f) if (lang == "zh" and os.path.exists(f)) else en_hist
        own = os.path.join(here, "history_" + lang + ".txt")   # historial antiguo traducido, si existe
        if os.path.exists(own):
            hist = open(own, encoding="utf-8").read()
        block = open(os.path.join(here, lang + ".txt"), encoding="utf-8").read().strip("\n")
        os.makedirs(d, exist_ok=True)
        open(f, "w", encoding="utf-8", newline="\n").write(block + "\n\n" + hist)
        print("Changelog (" + folder + "): version 2.7 en " + lang)

add_changelog(root)

# ---- Ayuda > Preguntas frecuentes: 7 preguntas nuevas al principio (patches/faq/<idioma>.txt). Los numeros de seccion
#      ({a}..{e}) se rellenan aqui. fr/ja/pt no tienen FAQ propia: se crea raw-xx = FAQ en ingles + las nuevas. ----
def add_faq(root):
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "faq")
    nums = {"a": "9.3", "b": "9.4", "c": "10.3", "d": "10.4", "e": "11"}
    en_path = os.path.join(root, "res/raw/help_faq.txt")
    if not os.path.exists(en_path):
        print("FAQ: no hay res/raw/help_faq.txt, se omite")
        return
    en_base = open(en_path, encoding="utf-8").read()
    for folder, lang in (("raw", "en"), ("raw-es", "es"), ("raw-de", "de"), ("raw-zh", "zh"),
                         ("raw-it", "it"), ("raw-fr", "fr"), ("raw-ja", "ja"), ("raw-pt", "pt")):
        d = os.path.join(root, "res", folder)
        f = os.path.join(d, "help_faq.txt")
        block = open(os.path.join(here, lang + ".txt"), encoding="utf-8").read().strip("\n")
        for k, v in nums.items():
            block = block.replace("{" + k + "}", v)
        first = block.split("\n", 1)[0]
        if os.path.exists(f):
            base = open(f, encoding="utf-8").read()
        else:
            base = en_base
            os.makedirs(d, exist_ok=True)
        if first in base:
            print("FAQ (" + folder + "): ya agregada")
            continue
        base = base.lstrip("\ufeff\n")
        open(f, "w", encoding="utf-8", newline="\n").write(block + "\n\n" + base)
        print("FAQ (" + folder + "): agregadas las preguntas nuevas en " + lang)

add_faq(root)

complete_manual(root)
add_help_multiplayer(root)

# ---- Ayuda > Acerca de: la base solo trae los creditos del DraStic original (Exophase, Lordus, xperia64...). Se agrega al final
#      una seccion que aclara que esta version es modificada y quien hace la emulacion en 64 bits (patches/about/<idioma>.txt:
#      1a linea = titulo, el resto = cuerpo). fr/ja/pt no tienen help_about propio: se crea raw-xx = el ingles + la seccion. ----
def add_about(root):
    here = os.path.join(os.path.dirname(os.path.abspath(__file__)), "about")
    en_path = os.path.join(root, "res/raw/help_about.txt")
    if not os.path.exists(en_path):
        print("Acerca de: no hay res/raw/help_about.txt, se omite")
        return
    en_base = open(en_path, encoding="utf-8").read()
    for folder, lang in (("raw", "en"), ("raw-es", "es"), ("raw-de", "de"), ("raw-zh", "zh"),
                         ("raw-it", "it"), ("raw-fr", "fr"), ("raw-ja", "ja"), ("raw-pt", "pt")):
        d = os.path.join(root, "res", folder)
        f = os.path.join(d, "help_about.txt")
        title, body = open(os.path.join(here, lang + ".txt"), encoding="utf-8").read().strip("\n").split("\n", 1)
        marker = "<t2>" + title
        if os.path.exists(f):
            base = open(f, encoding="utf-8").read()
        else:
            base = en_base
            os.makedirs(d, exist_ok=True)
        if marker in base:
            print("Acerca de (" + folder + "): ya agregada")
            continue
        sep = "--------------------------\n"
        open(f, "w", encoding="utf-8", newline="\n").write(
            base.rstrip() + "\n\n\n" + sep + marker + "\n" + sep + body + "\n")
        print("Acerca de (" + folder + "): agregada la seccion en " + lang)

add_about(root)

# italiano/chino y textos fijos (antes de copiar clases y layouts a la 2a instancia)
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import i18n
i18n.apply(root)

clone_second_instance(root)

# ---- aviso "On Android 10+, ..." (texto fijo en ingles): se traduce con Multiplayer.appText ----
_n = 0
for _d, _, _fs in os.walk(root):
    for _f in _fs:
        if not _f.endswith(".smali"):
            continue
        _p = os.path.join(_d, _f)
        _s = open(_p, encoding="utf-8").read()
        if "On Android 10+" not in _s or "Multiplayer;->appText" in _s:
            continue
        _s, _k = re.subn(r'(const-string(?:/jumbo)? ([vp]\d+), "On Android 10\+[^\n]*\n)',
                         lambda m: m.group(1) + ("\n    invoke-static/range {%s .. %s}, Lcom/dsemu/drastic/Multiplayer;->appText(Ljava/lang/String;)Ljava/lang/String;\n\n"
                                                 "    move-result-object %s\n") % (m.group(2), m.group(2), m.group(2)), _s)
        if _k:
            open(_p, "w", encoding="utf-8").write(_s)
            _n += _k
print("aviso Android 10+: %d sitio(s) traducido(s)" % _n)

# ---- Ayuda: el texto se leia con getApplicationContext(), que ignora el idioma elegido en la app (salia en el idioma
#      del telefono). Se lee con la propia pantalla, que ya viene envuelta por Lang.wrap(). ----
_n = 0
for _h in ("Help", "HelpB"):
    p = os.path.join(root, "smali/com/dsemu/drastic/ui/" + _h + "$b.smali")
    if not os.path.exists(p):
        continue
    s = open(p).read()
    old = ("    invoke-virtual {v3}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;\n\n"
           "    move-result-object v3\n\n")
    assert s.count(old) <= 1, "Help: mas de un getApplicationContext"
    if old in s:
        open(p, "w").write(s.replace(old, ""))
    _n += 1
assert _n, "no se encontro el lector de la Ayuda"
print("Ayuda: usa el idioma elegido en la app")

# ---- Menu principal: los botones son imagenes y la base no las trae en frances ni portugues (patches/menu/). ----
def add_menu_buttons(root):
    import shutil
    src = os.path.join(os.path.dirname(os.path.abspath(__file__)), "menu")
    for folder in sorted(os.listdir(src)):
        dst = os.path.join(root, "res", folder)
        os.makedirs(dst, exist_ok=True)
        for name in os.listdir(os.path.join(src, folder)):
            shutil.copyfile(os.path.join(src, folder, name), os.path.join(dst, name))
        print("Menu principal: botones en " + folder)

add_menu_buttons(root)

# ---- Titulo "DraStic+" en los fondos del menu principal (patches/title/) ----
import shutil
_title = os.path.join(os.path.dirname(os.path.abspath(__file__)), "title")
for _folder in sorted(os.listdir(_title)):
    for _name in os.listdir(os.path.join(_title, _folder)):
        _dst = os.path.join(root, "res", _folder, _name)
        assert os.path.exists(_dst), "no se encontro el fondo " + _folder + "/" + _name
        shutil.copyfile(os.path.join(_title, _folder, _name), _dst)
print("Menu principal: titulo DraStic+")


# ---- estados guardados y autodisparo (32 y 64 bits), al final para incluir la copia de la instancia 2 ----
_hits = {"saveState": 0, "loadState": 0, "autoFire": 0}
for _p in glob.glob(os.path.join(root, "smali*/**/*.smali"), recursive=True):
    if os.path.basename(_p).startswith("Multiplayer"):
        continue
    _s = open(_p, encoding="utf-8").read()
    _new = _s
    for _name, _sig in (("saveState", "(IZ)Z"), ("loadState", "(I)Z")):
        _old = "Lcom/dsemu/drastic/DraSticJNI;->" + _name + _sig
        _hits[_name] += _new.count(_old)
        _new = _new.replace(_old, "Lcom/dsemu/drastic/Multiplayer;->" + _name + "App" + _sig)
    if "Multiplayer;->autoFire" not in _new:
        _new, _n = re.subn(r"\n    (invoke-static \{[vp]\d+, [vp]\d+, ([vp]\d+)\}, Lcom/dsemu/drastic/DraSticJNI;->updateInput\(III\)V)",
                           r"\n    invoke-static {\2}, Lcom/dsemu/drastic/Multiplayer;->autoFire(I)I\n\n    move-result \2\n\n    \1", _new)
        _hits["autoFire"] += _n
    if os.path.basename(_p) in ("StateIo.smali", "StateIoB.smali") and "Multiplayer;->stateImported" not in _new:
        _new, _n = re.subn(r"(\n\.method static importState\([^\n]*\n    \.(?:locals|registers) \d+\n)",
                           r"\1\n    invoke-static {}, Lcom/dsemu/drastic/Multiplayer;->stateImported()V\n", _new)
        assert _n == 1, "no se encontro StateIo.importState"
    if _new != _s:
        open(_p, "w", encoding="utf-8").write(_new)
print("estados y autodisparo: %s" % _hits)

# ---- ventanas originales: mismo claro/oscuro que la app (ThemedBuilder.java). Va al final: otros parches
#      buscan el texto AlertDialog$Builder ----
import glob, re
themed = 0
rx = re.compile(r"new-instance ([vp]\d+), Landroid/app/AlertDialog\$Builder;(.*?)invoke-direct(/range)? \{\1(, [vp]\d+| \.\. [vp]\d+)\}, "
                r"Landroid/app/AlertDialog\$Builder;-><init>\(Landroid/content/Context;\)V", re.S)
for p in glob.glob(os.path.join(root, "smali*/**/*.smali"), recursive=True):
    if os.path.basename(p).startswith("Multiplayer"):
        continue
    s = open(p, encoding="utf-8").read()
    s, n = rx.subn(lambda m: "new-instance %s, Lcom/dsemu/drastic/ThemedBuilder;%sinvoke-direct%s {%s%s}, "
                   "Lcom/dsemu/drastic/ThemedBuilder;-><init>(Landroid/content/Context;)V"
                   % (m[1], m[2], m[3] or "", m[1], m[4]), s)
    if n:
        open(p, "w", encoding="utf-8").write(s)
        themed += n
assert themed, "no se encontraron ventanas para el tema"
print("tema de ventanas: %d" % themed)

# ---- pantalla del logo: el fondo se corrige cada vez que la app la dibuja (T0), no solo al volver a ella ----
mains = 0
for p in glob.glob(os.path.join(root, "smali*/com/dsemu/drastic/DraSticActivity*.smali")):
    s = open(p, encoding="utf-8").read()
    m = re.search(r"\.method private T0\(\)V\n.*?\.end method", s, re.S)
    if not m or "Multiplayer;->mainReady" in m[0]:
        continue
    body, n = re.subn(r"\n    return-void\n", "\n    invoke-static/range {p0 .. p0}, "
                      "Lcom/dsemu/drastic/Multiplayer;->mainReady(Landroid/app/Activity;)V\n\n    return-void\n", m[0])
    assert n, "T0 sin return-void en " + p
    open(p, "w", encoding="utf-8").write(s[:m.start()] + body + s[m.end():])
    mains += 1
assert mains, "no se encontro DraSticActivity.T0()"
print("fondo principal: %d pantallas" % mains)
