#!/usr/bin/env python3
"""crear_parche.py ORIGINAL.apk COMPILADO.apk SALIDA.bin   (pip install bsdiff4 pillow numpy)

Crea el parche que aplica web/apk.js. Solo guarda diferencias respecto al DraStic original.
Despues hay que firmar con tools/firmar.mjs."""
import sys, io, re, json, zlib, struct, hashlib, zipfile
import bsdiff4.core, numpy as np
from PIL import Image

FIRMA = re.compile(r'^META-INF/(MANIFEST\.MF|.*\.(SF|RSA|DSA|EC))$')
sha = lambda d: hashlib.sha256(d).hexdigest()

def pixeles(png):
    """RGBA tal como lo calcula apk.js, o None si ahi no se puede usar el modo de pixeles."""
    if png[:4] != b'\x89PNG' or png[24] != 8 or png[28] or b'npTc' in png:
        return None
    im = Image.open(io.BytesIO(png))
    if im.mode in ('L', 'LA', 'RGB'):
        im.info.pop('transparency', None)
    return np.asarray(im.convert('RGBA'))

def png_plano(a):
    """Los mismos bytes que genera pngConCambios()."""
    h, w = a.shape[:2]
    filas = np.zeros((h, w * 4 + 1), np.uint8)
    filas[:, 1:] = a.reshape(h, w * 4)
    filas = filas.tobytes()
    z = bytearray(b'\x78\x01')
    for i in range(0, len(filas), 65535):
        c = filas[i:i + 65535]
        z += bytes([i + 65535 >= len(filas)]) + struct.pack('<HH', len(c), 0xffff ^ len(c)) + c
    z += struct.pack('>I', zlib.adler32(filas))
    trozo = lambda t, c: struct.pack('>I', len(c)) + t + c + struct.pack('>I', zlib.crc32(t + c))
    return (b'\x89PNG\r\n\x1a\n' + trozo(b'IHDR', struct.pack('>II5B', w, h, 8, 6, 0, 0, 0))
            + trozo(b'IDAT', bytes(z)) + trozo(b'IEND', b''))

def main():
    original, compilado, salida = sys.argv[1:4]
    crudo = open(original, 'rb').read()
    orig, pos, src = {}, {}, bytearray()
    for i in zipfile.ZipFile(io.BytesIO(crudo)).infolist():
        if not FIRMA.match(i.filename):
            d = zipfile.ZipFile(original).read(i)
            orig[i.filename], pos[i.filename] = d, len(src)
            src += d
    por_hash = {sha(d): n for n, d in orig.items() if d}
    imagenes = {n: p for n, d in orig.items() if (p := pixeles(d)) is not None}

    archivos, datos, resumen = [], bytearray(), {'copia': 0, 'pixeles': 0, 'diferencias': 0, 'nuevo': 0}
    z = zipfile.ZipFile(compilado)
    for info in z.infolist():
        n = info.filename
        if FIRMA.match(n):
            continue
        d = z.read(info)
        base, final, ops, tipo = None, d, None, None
        if sha(d) in por_hash:
            m = por_hash[sha(d)]
            ops, tipo = [[pos[m], len(d)]], 'copia'
        if ops is None and (p := pixeles(d)) is not None:
            # La imagen original de la que sale: mismo nombre, o la mas parecida del mismo tamano.
            cand = [(np.all(o == p, axis=2).mean(), m == n, m) for m, o in imagenes.items() if o.shape == p.shape]
            if cand:
                parecido, mismo, m = max(cand, key=lambda c: (c[1], c[0]))
                if mismo or parecido > 0.5:
                    x = zlib.compress((imagenes[m] ^ p).tobytes(), 9)
                    final = png_plano(p)
                    ops, tipo = [[-2, len(x), pos[m], len(orig[m])]], 'pixeles'
                    datos += x
        if ops is None:
            if n in orig:
                base = n
            elif n.endswith('.dex'):
                base = 'classes.dex'
            elif n.startswith('lib/'):
                abi, so = n.split('/')[1:3]
                igual = [m for m in orig if m.startswith(f'lib/{abi}/') and so.endswith(m.split('/')[-1][3:])]
                base = max(igual, key=len) if igual else None
            if not base and n.endswith('_b.xml') and n[:-6] + '.xml' in orig:
                base = n[:-6] + '.xml'
            if base:
                v = orig[base]
                control, dif, extra = bsdiff4.core.diff(v, d)
                q = e = 0
                pasos = []
                # 3 enteros de 8 bytes por paso, en signo y magnitud
                v64 = [n & (2**63 - 1) if n < 2**63 else -(n & (2**63 - 1)) for n in struct.unpack('<%dQ' % (len(control) // 8), control)]
                for x, y, s in zip(v64[::3], v64[1::3], v64[2::3]):
                    datos += dif[q:q + x] + extra[e:e + y]
                    q, e = q + x, e + y
                    pasos.append([x, y, s])
                ops, tipo = [[-3, pos[base], len(v), pasos]], 'diferencias'
            else:
                ops, tipo = [[-1, len(d)]], 'nuevo'
                datos += d
        resumen[tipo] += 1
        archivos.append({'n': n, 's': info.compress_type == 0, 'h': sha(final), 'o': ops})

    cab = json.dumps({'files': archivos, 'origen': sha(crudo)}, separators=(',', ':')).encode()
    open(salida, 'wb').write(zlib.compress(struct.pack('<I', len(cab)) + cab + bytes(datos), 9))
    print(salida, resumen)

main()
