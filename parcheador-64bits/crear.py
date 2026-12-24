#!/usr/bin/env python3
"""Uso: crear.py apktool.jar original.apk modificado.apk"""
import sys, json, difflib, shutil, tempfile, os
from comun import *

jar, apk_o, apk_m = sys.argv[1:]
tmp = tempfile.mkdtemp()
o, m = tmp + '/o', tmp + '/m'
desarmar(jar, apk_o, o)
desarmar(jar, apk_m, m)
fo, fm = archivos(o), archivos(m)
por_hash = {sha(leer(o, r)): r for r in fo}
aqui = os.path.dirname(os.path.abspath(__file__)) + '/parche'
shutil.rmtree(aqui, ignore_errors=True)
os.makedirs(aqui + '/nuevos')
plan = {'texto': {}, 'bytes': {}, 'nuevos': {}, 'copias': {}, 'derivados': {}, 'nombres': [], 'borrar': sorted(fo - fm)}
n = 0
def base_de(r):
    if r.startswith('smali') and r.endswith('B.smali') and r not in fo:
        x = r[:-7] + '.smali'
        if x in fm:
            return x
    if r.startswith('smali') and r not in fo and '$' in r:
        cab, cola = r.split('$', 1)
        x = cab[:-1] + '$' + cola
        if cab.endswith('B') and x in fm:
            return x
derivados = {r: base_de(r) for r in fm if base_de(r)}
nombres = {r.split('/', 1)[1][:-7].split('$')[0][:-1] for r in derivados}
plan['nombres'] = sorted(nombres)
for r in sorted(fm):
    if r == MOTOR:
        continue
    b = leer(m, r)
    if r in derivados:
        x = derivados[r]
        plan['derivados'][r] = {'base': x, 'ops': diferencias(renombrar(leer(m, x), nombres), b)}
        continue
    a = leer(o, r) if r in fo else None
    if a == b:
        continue
    if a is not None and r.endswith(TEXTO):
        la, lb = a.split(b'\n'), b.split(b'\n')
        ops = [[i1, i2, [x.decode() for x in lb[j1:j2]]] for t, i1, i2, j1, j2 in
               difflib.SequenceMatcher(None, la, lb, autojunk=False).get_opcodes() if t != 'equal']
        plan['texto'][r] = {'sha': sha(a), 'ops': ops}
    elif a is not None and r.endswith('.so') and len(a) == len(b):
        plan['bytes'][r] = {'sha': sha(a), 'ops': [[i, b[i]] for i in range(len(a)) if a[i] != b[i]]}
    elif sha(b) in por_hash:
        plan['copias'][r] = por_hash[sha(b)]
    else:
        plan['nuevos'][r] = f'{n:04d}'
        with open(f'{aqui}/nuevos/{n:04d}', 'wb') as f:
            f.write(b)
        n += 1
adelgazar(o, aqui, plan)
with open(aqui + '/plan.json', 'w', encoding='utf-8') as f:
    json.dump(plan, f, ensure_ascii=False, indent=1)
print({k: len(v) for k, v in plan.items()})
shutil.rmtree(tmp)
