#!/usr/bin/env python3
"""Uso: python parchear.py TuDrastic-r2.6.0.4a.apk libdrastic_arm64.so
Necesita Java y, en esta carpeta, apktool.jar (2.9.3) y uber-apk-signer.jar (1.3.0)."""
import sys, os, json, zlib, shutil, subprocess, tempfile, glob
from comun import *

def clave_propia():
    """Crea (una sola vez) la clave de firma de esta computadora y devuelve las opciones para firmar."""
    carpeta = os.path.join(os.path.expanduser('~'), '.nucleodual64')
    ruta = os.path.join(carpeta, 'mi-clave.jks')
    # La contrasena no protege nada por si sola: lo que no se debe compartir es el archivo.
    alias, contra = 'nucleodual64', 'nucleodual64'
    if not os.path.exists(ruta):
        keytool = shutil.which('keytool')
        if not keytool:
            info = subprocess.run(['java', '-XshowSettings:properties', '-version'],
                                  capture_output=True, text=True, check=True).stderr
            casa = next(x.split('=', 1)[1].strip() for x in info.splitlines() if 'java.home =' in x)
            keytool = os.path.join(casa, 'bin', 'keytool')
        os.makedirs(carpeta, exist_ok=True)
        subprocess.run([keytool, '-genkeypair', '-keystore', ruta, '-storetype', 'JKS', '-alias', alias,
                        '-storepass', contra, '-keypass', contra, '-keyalg', 'RSA', '-keysize', '2048',
                        '-validity', '10000', '-dname', 'CN=Mi copia'], check=True)
        print('Se creo tu clave de firma en', ruta)
        print('Guarda una copia y no la compartas: la necesitas para actualizar sin desinstalar.')
    return ['--ks', ruta, '--ksAlias', alias, '--ksPass', contra, '--ksKeyPass', contra]

def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    aqui = os.path.dirname(os.path.abspath(__file__))
    jar, firmador = aqui + '/apktool.jar', aqui + '/uber-apk-signer.jar'
    for j in (jar, firmador):
        if not os.path.exists(j):
            sys.exit('Falta ' + os.path.basename(j))
    with open(sys.argv[2], 'rb') as f:
        motor = f.read()
    if motor[:4] != b'\x7fELF' or motor[18:20] != b'\xb7\x00':
        sys.exit('El motor debe ser una libreria .so de 64 bits (arm64).')
    with open(sys.argv[1], 'rb') as f:
        if sha(f.read()) != ORIGINAL:
            sys.exit('Ese APK no es el DraStic r2.6.0.4a original. No se hizo nada.')
    with open(aqui + '/parche/plan.json', encoding='utf-8') as f:
        plan = json.load(f)
    with tempfile.TemporaryDirectory() as tmp:
        d = tmp + '/d'
        # apktool.yml guarda el nombre del APK: se usa uno fijo para que sirva cualquier nombre.
        copia = tmp + '/Drastic_r2_6_0_4a_original.apk'
        shutil.copy(sys.argv[1], copia)
        desarmar(jar, copia, d)
        copias = {dst: leer(d, src) for dst, src in plan['copias'].items()}
        hechos = {r: aplicar(leer(d, c['base']), c['ops']) for r, c in plan.get('deltas', {}).items()}
        for r, c in plan.get('pixeles', {}).items():
            w, h, px = png_rgba(leer(d, c['base']))
            with open(f"{aqui}/parche/nuevos/{c['archivo']}", 'rb') as f:
                hechos[r] = png_nuevo(w, h, xor(px, zlib.decompress(f.read())))
        def escribir(ruta, data):
            p = os.path.join(d, ruta)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            with open(p, 'wb') as f:
                f.write(data)
        def base(ruta, esperado):
            data = leer(d, ruta)
            if sha(data) != esperado:
                sys.exit('No coincide ' + ruta + '. Usa apktool 2.9.3.')
            return data
        for r, c in plan['texto'].items():
            lineas = base(r, c['sha']).split(b'\n')
            for i1, i2, nuevas in reversed(c['ops']):
                lineas[i1:i2] = [x.encode() for x in nuevas]
            escribir(r, b'\n'.join(lineas))
        for r, c in plan['bytes'].items():
            data = bytearray(base(r, c['sha']))
            for i, v in c['ops']:
                data[i] = v
            escribir(r, bytes(data))
        for r in plan['borrar']:
            os.remove(os.path.join(d, r))
        for r, data in copias.items():
            escribir(r, data)
        for r, data in hechos.items():
            escribir(r, data)
        for r, nombre in plan['nuevos'].items():
            with open(f'{aqui}/parche/nuevos/{nombre}', 'rb') as f:
                escribir(r, f.read())
        nombres = set(plan['nombres'])
        for r, c in plan['derivados'].items():
            escribir(r, aplicar(renombrar(leer(d, c['base']), nombres), c['ops']))
        escribir(MOTOR, motor)
        sin_firma = tmp + '/DraStic-mod.apk'
        subprocess.run(['java', '-jar', jar, 'b', '-o', sin_firma, d], check=True)
        subprocess.run(['java', '-jar', firmador, '-a', sin_firma, '-o', tmp + '/firmado'] + clave_propia(), check=True)
        salida = 'DraStic_2.7.1-64bits - BETA (unofficial) - mod by ぐ manuel ゞ.apk'
        shutil.copy(glob.glob(tmp + '/firmado/*.apk')[0], salida)
        print('Listo:', salida)

main()
