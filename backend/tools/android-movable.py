#!/usr/bin/env python3
"""Which shared files can move to :core right now?

A file can only move if everything it references inside the app package moves with it (or is already in
:core). This computes the dependency-closed set for the chosen parity classes and lists the blockers, plus
traps: brand literals that parity normalized away (must become BrandConfig members) and BuildConfig use.

  PARITY_CALLME=~/Documents/TaxiAndroid/callme PARITY_MING=~/Documents/TaxiAndroid/mingalarpar \\
    python3 tools/android-movable.py IDENTICAL            # or: IDENTICAL NEAR
"""
import json, os, re, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
CALLME = os.path.expanduser(os.environ.get('PARITY_CALLME', '~/Documents/TaxiAndroid/callme'))
MING = os.path.expanduser(os.environ.get('PARITY_MING', '~/Documents/TaxiAndroid/mingalarpar'))
P = 'com.christayza.pickuptaxi'
C = os.path.join(CALLME, 'src/main/java', P.replace('.', '/')) + '/'
M = os.path.join(MING, 'src/main/java/com/chris/mingalarpar') + '/'
BRAND_C = re.compile(r'CallMe|Call Me|callme|CALLME|callmetaxi|kaitykoko')
BRAND_M = re.compile(r'Mingalar|mingalar|MINGALAR|kaitykoko')

classes = set(sys.argv[1:] or ['IDENTICAL'])
env = dict(os.environ, PARITY_CALLME=CALLME, PARITY_MING=MING)
tmp = os.path.join('/tmp', f'parity-{os.getpid()}.json')
subprocess.run([sys.executable, os.path.join(HERE, 'android-parity.py'), '--json', tmp], env=env, check=True, stdout=subprocess.DEVNULL)
rows = json.load(open(tmp)); os.unlink(tmp)
cand = {r['path'] for r in rows if r['area'] == 'main' and r['cls'] in classes}

decl = {}
for d, _, fs in os.walk(C):
    for f in fs:
        if f.endswith('.kt'):
            rel = os.path.relpath(os.path.join(d, f), C); src = open(os.path.join(d, f)).read()
            pkg = re.search(r'^package\s+([\w.]+)', src, re.M).group(1)
            for n in re.findall(r'^(?:(?:private|internal|public|data|sealed|enum|abstract|open|inline|value|annotation|const)\s+)*'
                                r'(?:class|object|interface|fun|val|var|typealias)\s+(?:<[^>]+>\s*)?(?:[\w.]+\.)?(\w+)', src, re.M):
                decl.setdefault((pkg, n), rel)


def deps(rel):
    src = open(C + rel).read(); pkg = re.search(r'^package\s+([\w.]+)', src, re.M).group(1); out = set()
    for full in re.findall(re.escape(P) + r'\.[\w.]+', src):
        p, _, n = full.rpartition('.')
        if (p, n) in decl: out.add(decl[(p, n)])
    words = set(re.findall(r'\b[A-Za-z_]\w*\b', src))
    for (p, n), f in decl.items():
        if p == pkg and n in words: out.add(f)
    out.discard(rel); return out


movable = set(cand); blockers = {}
changed = True
while changed:
    changed = False
    for r in sorted(movable):
        missing = deps(r) - movable
        if missing:
            movable.discard(r); blockers[r] = sorted(missing); changed = True

print(f'{"+".join(sorted(classes))}: {len(cand)} files · movable now (dependency-closed): {len(movable)} · blocked: {len(blockers)}\n')
print('## movable now  (flags: B = brand literal differs -> BrandConfig member, R = uses R.*, BC = uses BuildConfig)')
for r in sorted(movable):
    strip = lambda t: re.sub(r'com\.christayza\.pickuptaxi|com\.chris\.mingalarpar', 'PKG', t)
    s = strip(open(C + r).read()); sm = strip(open(M + r).read()) if os.path.isfile(M + r) else ''
    flags = []
    if BRAND_C.search(s) or BRAND_M.search(sm): flags.append('B')
    if re.search(r'\bR\.\w+\.', s): flags.append('R')
    if 'BuildConfig' in s: flags.append('BC')
    print(f'  {"[" + ",".join(flags) + "] " if flags else ""}{r}')
print('\n## blocked: move these blockers first (most frequent first)')
count = {}
for d in blockers.values():
    for x in d: count[x] = count.get(x, 0) + 1
for x, n in sorted(count.items(), key=lambda kv: -kv[1])[:15]:
    cls = next((r['cls'] for r in rows if r['area'] == 'main' and r['path'] == x), '?')
    print(f'  {n:3d} files wait on {x}  ({cls})')
