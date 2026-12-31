#!/usr/bin/env python3
"""Cambios solo para el APK de 32 bits, sobre la carpeta ya parchada: nombre y "Reiniciar juego"."""
import glob, os, re, sys

root = sys.argv[1]

def sub(path, old, new):
    s = open(path, encoding="utf-8").read()
    assert s.count(old) == 1, "no se encontro %r en %s" % (old, path)
    open(path, "w", encoding="utf-8").write(s.replace(old, new))
    print(os.path.basename(path) + ": parchado (32 bits)")

sub(os.path.join(root, "res/values/strings.xml"), "DraStic+ (64Bits)", "DraStic+ (32Bits)")
reset = "invoke-static {}, Lcom/dsemu/drastic/DraSticJNI;->resetDS()V"
files = [p for p in glob.glob(os.path.join(root, "smali*/**/GameMenu*.smali"), recursive=True)
         if reset in open(p, encoding="utf-8").read()]
assert files, "no se encontro Reiniciar juego"
for p in files:
    sub(p, reset, "invoke-static {}, Lcom/dsemu/drastic/Multiplayer;->reset32()V")

# arranque por firmware: el motor con BIOS se carga si existe la marca bios32.on
jni = os.path.join(root, "smali/com/dsemu/drastic/DraSticJNI.smali")
sub(jni, 'const-string v1, "drastic_compat"',
    "invoke-static {}, Lcom/dsemu/drastic/Multiplayer;->engine32()Ljava/lang/String;\n\n    move-result-object v1")

# Wi-Fi local: pausar y salir del juego pasan por Multiplayer, como lo hace el motor de 64 bits
for sig, name in (("pauseSystem(I)V", "pause32(I)V"), ("quitSystem()V", "quit32()V"),
                  ("insertGame(Ljava/lang/String;IZJ)Z", "insertGame32(Ljava/lang/String;IZJ)Z"),
                  ("setAudioVolume(I)V", "setVolume32(I)V")):
    old = "Lcom/dsemu/drastic/DraSticJNI;->" + sig
    hits = 0
    for p in glob.glob(os.path.join(root, "smali*/**/*.smali"), recursive=True):
        if os.path.basename(p).startswith("Multiplayer"):
            continue
        s = open(p, encoding="utf-8").read()
        n = len(re.findall("invoke-static(?:/range)? \\{[^}]*\\}, " + re.escape(old), s))
        if n:
            open(p, "w", encoding="utf-8").write(s.replace(old, "Lcom/dsemu/drastic/Multiplayer;->" + name))
            hits += n
    assert hits, "no se encontro " + sig
    print("%s: %d llamadas (32 bits)" % (sig, hits))

# ---- Ayuda: el APK de 32 bits no debe presentarse como de 64 bits ----
FAQ32 = {
    "raw": "A: Yes. This is the 32-bit version (armeabi-v7a).",
    "raw-es": "R: Sí. Esta es la versión de 32 bits (armeabi-v7a).",
    "raw-de": "A: Ja. Dies ist die 32-Bit-Version (armeabi-v7a).",
    "raw-fr": "R : Oui. Ceci est la version 32 bits (armeabi-v7a).",
    "raw-it": "R: Sì. Questa è la versione a 32 bit (armeabi-v7a).",
    "raw-pt": "R: Sim. Esta é a versão de 32 bits (armeabi-v7a).",
    "raw-ja": "A：はい。これは32ビット版(armeabi-v7a)です。",
    "raw-zh": "答：可以。这是32位版本 (armeabi-v7a)。",
}
here = os.path.dirname(os.path.abspath(__file__))

def edit(path, fn):
    s = open(path, encoding="utf-8").read()
    new = fn(s)
    assert new != s, "sin cambios en " + path
    open(path, "w", encoding="utf-8", newline="\n").write(new)
    print(os.path.relpath(path, root) + ": parchado (32 bits)")

def changelog32(s, lang):
    nuevo = open(os.path.join(here, "changelog32", lang + ".txt"), encoding="utf-8").read().strip("\n")
    s, n = re.subn(r"<b>Version 2\.7\.2 \(64 Bits\).*?(?=\n\n<b>Version )", lambda m: nuevo, s, count=1, flags=re.S)
    assert n == 1, "no se encontro la version 2.7.2 en el registro de cambios " + lang
    s = re.sub(r"^(<b>Version 2\.7[\d.]* )\(64 Bits\)", r"\1(32 Bits)", s, flags=re.M)
    return s

def faq32(answer):
    def fn(s):
        lines = s.split("\n")
        assert "64" in lines[1], "la primera respuesta del FAQ cambio"
        lines[1] = answer
        return "\n".join(lines)
    return fn

for folder, answer in FAQ32.items():
    res = os.path.join(root, "res", folder)
    edit(os.path.join(res, "help_changelog.txt"), lambda s: changelog32(s, folder[4:] or "en"))
    edit(os.path.join(res, "help_faq.txt"), faq32(answer))

# Instrucciones: quitar la nota "el multijugador solo funciona con el motor de 64 bits"
notes = set()
for p in glob.glob(os.path.join(here, "help_multiplayer", "??.txt")):
    notes.update(l for l in open(p, encoding="utf-8").read().split("\n") if re.search("64.?([Bb]it|ビット|位)", l))
for p in glob.glob(os.path.join(root, "res/raw*/drastic_readme.txt")):
    s = open(p, encoding="utf-8").read()
    new = "\n".join(l for l in s.split("\n") if l not in notes)
    if new != s:
        edit(p, lambda _: new)

# Lista de juegos: no descomprimir cada archivo en el hilo de la pantalla ("no responde")
files = [p for n in ("RomSelector$e.smali", "RomSelectorB$e.smali")
         for p in glob.glob(os.path.join(root, "smali*/com/dsemu/drastic/ui", n))]
assert files, "no se encontro la lista de juegos"
for p in files:
    sub(p, "Lcom/dsemu/drastic/DraSticJNI;->isNdsFile(Ljava/lang/String;)Z",
        "Lcom/dsemu/drastic/Multiplayer;->isNdsList(Ljava/lang/String;)Z")

# Carpeta system que Android no deja listar: no cerrarse
p = glob.glob(os.path.join(root, "smali*/f0/a.smali"))[0]
s = open(p, encoding="utf-8").read()
s, n = re.subn(r"(->q\(Landroid/content/Context;\)\[Lcom/dsemu/drastic/filesystem/b;\s+move-result-object v0\n)",
               r"\1\n    if-eqz v0, :sin_lista\n", s)
assert n == 1, "no se encontro la lectura de system"
s, n = re.subn(r"(\n    return v2\n)", r"\n    :sin_lista\1", s)
assert n == 1, "no se encontro el retorno"
open(p, "w", encoding="utf-8").write(s)
print("f0/a.smali: parchado")
