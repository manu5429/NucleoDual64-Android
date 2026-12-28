# Uso (desde la raiz): python3 tools/meter_motor.py libdrastic_arm64.so ; despues vuelve a firmar.
import sys, zlib, json, struct, hashlib, re
motor = open(sys.argv[1], 'rb').read()
b = zlib.decompress(open('web/parche.bin', 'rb').read())
n = struct.unpack('<I', b[:4])[0]
h = json.loads(b[4:4+n])
p, datos, hechos = 4 + n, [], 0
for f in h['files']:
    ini = p
    for o in f['o']:
        if o[0] == -3: p += sum(x + y for x, y, z in o[3])
        elif o[0] < 0: p += o[1]
    if f['n'] == 'lib/arm64-v8a/libdrastic_arm64.so':
        f['o'] = [[-1, len(motor)]]
        f['h'] = hashlib.sha256(motor).hexdigest()
        datos.append(motor)
        hechos += 1
    else:
        datos.append(b[ini:p])
assert hechos == 1 and p == len(b)
j = json.dumps(h, separators=(',', ':')).encode()
open('web/parche.bin', 'wb').write(zlib.compress(struct.pack('<I', len(j)) + j + b''.join(datos), 9))
t = open('web/index.html', encoding='utf-8').read()
t = re.sub(r'(libdrastic_arm64\.so\):<br><code[^>]*>)[0-9a-f]{64}', lambda m: m[1] + hashlib.sha256(motor).hexdigest(), t)
assert hashlib.sha256(motor).hexdigest() in t
open('web/index.html', 'w', encoding='utf-8').write(t)
