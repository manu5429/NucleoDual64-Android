import zlib
import hashlib, os, subprocess, re, difflib

ORIGINAL = 'be180f0b6d31c9528e2df6441d995e26cbdcaf817931b79da98ae6860e37e6c5'
TEXTO = ('.smali', '.xml', '.yml', '.txt')

def sha(data):
    return hashlib.sha256(data).hexdigest()

def desarmar(jar, apk, destino):
    subprocess.run(['java', '-jar', jar, 'd', '-q', '-f', '-o', destino, apk], check=True)

def archivos(raiz):
    salida = set()
    for base, _, nombres in os.walk(raiz):
        for n in nombres:
            ruta = os.path.relpath(os.path.join(base, n), raiz).replace(os.sep, '/')
            if not ruta.startswith(('original/', 'build/')):
                salida.add(ruta)
    return salida

def leer(raiz, ruta):
    with open(os.path.join(raiz, ruta), 'rb') as f:
        data = f.read()
    if ruta.endswith(TEXTO):
        data = data.replace(b'\r\n', b'\n')
    if ruta.endswith('.smali'):  # quita datos de depuracion
        data = re.sub(rb'(?m)^[ \t]*(\.line \d+|\.source .*)\n', b'', data)
    return data

MOTOR = 'lib/arm64-v8a/libdrastic_arm64.so'

def renombrar(data, nombres):
    """Copia de una clase para la 2da instancia: anade B a los nombres de clase."""
    return re.sub(rb'L(com/dsemu/drastic/[\w/]+)(?=[;$])',
                  lambda m: m.group(0) + (b'B' if m.group(1).decode() in nombres else b''), data)

def diferencias(a, b):
    la, lb = a.split(b'\n'), b.split(b'\n')
    return [[i1, i2, [x.decode() for x in lb[j1:j2]]] for t, i1, i2, j1, j2 in
            difflib.SequenceMatcher(None, la, lb, autojunk=False).get_opcodes() if t != 'equal']

def aplicar(data, ops):
    lineas = data.split(b'\n')
    for i1, i2, nuevas in reversed(ops):
        lineas[i1:i2] = [x.encode() for x in nuevas]
    return b'\n'.join(lineas)

# --- Graficos y textos: solo se guardan las diferencias con tu APK ---
def png_rgba(data):
    """PNG de 8 bits sin entrelazado -> (ancho, alto, pixeles RGBA)."""
    pos, idat, pal, trns = 8, b'', b'', b''
    while pos < len(data):
        n = int.from_bytes(data[pos:pos+4], 'big')
        tipo, c = data[pos+4:pos+8], data[pos+8:pos+8+n]
        pos += 12 + n
        if tipo == b'IHDR':
            w, h = int.from_bytes(c[:4], 'big'), int.from_bytes(c[4:8], 'big')
            bits, color, entre = c[8], c[9], c[12]
        elif tipo == b'IDAT': idat += c
        elif tipo == b'PLTE': pal = c
        elif tipo == b'tRNS': trns = c
    if bits != 8 or entre or (trns and color != 3):
        raise ValueError('PNG no soportado')
    k = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[color]
    crudo, paso = zlib.decompress(idat), w * k
    previa, filas = bytearray(paso), []
    for y in range(h):
        f = crudo[y*(paso+1)]
        fila = bytearray(crudo[y*(paso+1)+1:(y+1)*(paso+1)])
        for i in range(paso):
            a = fila[i-k] if i >= k else 0
            b, c = previa[i], previa[i-k] if i >= k else 0
            if f == 1: fila[i] = (fila[i] + a) & 255
            elif f == 2: fila[i] = (fila[i] + b) & 255
            elif f == 3: fila[i] = (fila[i] + (a + b) // 2) & 255
            elif f == 4:
                p = a + b - c
                pa, pb, pc = abs(p-a), abs(p-b), abs(p-c)
                fila[i] = (fila[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        filas.append(fila)
        previa = fila
    s = b''.join(filas)
    out = bytearray()
    for i in range(0, len(s), k):
        v = s[i:i+k]
        if color == 6: out += v
        elif color == 2: out += v + b'\xff'
        elif color == 0: out += bytes((v[0], v[0], v[0], 255))
        elif color == 4: out += bytes((v[0], v[0], v[0], v[1]))
        else: out += pal[3*v[0]:3*v[0]+3] + bytes((trns[v[0]] if v[0] < len(trns) else 255,))
    return w, h, bytes(out)

def png_nuevo(w, h, px):
    def trozo(t, c):
        return len(c).to_bytes(4, 'big') + t + c + zlib.crc32(t + c).to_bytes(4, 'big')
    filas = b''.join(b'\0' + px[y*w*4:(y+1)*w*4] for y in range(h))
    ihdr = w.to_bytes(4, 'big') + h.to_bytes(4, 'big') + bytes((8, 6, 0, 0, 0))
    return b'\x89PNG\r\n\x1a\n' + trozo(b'IHDR', ihdr) + trozo(b'IDAT', zlib.compress(filas, 9)) + trozo(b'IEND', b'')

def xor(a, b):
    return (int.from_bytes(a, 'big') ^ int.from_bytes(b, 'big')).to_bytes(len(a), 'big')

def adelgazar(original, carpeta, plan):
    """Cambia archivos casi iguales a los de DraStic por solo sus diferencias."""
    plan.setdefault('pixeles', {})
    plan.setdefault('deltas', {})
    textos = [r for r in archivos(original) if r.startswith('res/raw') and r.endswith('.txt')]
    for r, nombre in list(plan['nuevos'].items()):
        ruta = f'{carpeta}/nuevos/{nombre}'
        with open(ruta, 'rb') as f:
            nuevo = f.read()
        if r.endswith('.png') and 'radial_menu' in r:
            base = r if os.path.exists(os.path.join(original, r)) else None
            if not base: continue
            w, h, a = png_rgba(leer(original, base))
            w2, h2, b = png_rgba(nuevo)
            if (w, h) != (w2, h2): continue
            with open(ruta, 'wb') as f:
                f.write(zlib.compress(xor(a, b), 9))
            plan['pixeles'][r] = {'base': base, 'archivo': nombre}
        elif r.startswith('res/raw') and r.endswith('.txt'):
            lineas = set(nuevo.split(b'\n'))
            mismos = [t for t in textos if t.split('/')[-1] == r.split('/')[-1]]
            if not mismos: continue
            base = max(mismos, key=lambda t: len(lineas & set(leer(original, t).split(b'\n'))))
            plan['deltas'][r] = {'base': base, 'ops': diferencias(leer(original, base), nuevo)}
            os.remove(ruta)
        else: continue
        del plan['nuevos'][r]
