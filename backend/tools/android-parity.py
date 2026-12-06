#!/usr/bin/env python3
"""Android parity analyzer for the two taxi apps (Call Me / Mingalarpar).

Compares every Kotlin source, resource and test file of the two local projects after normalizing the
things that are *supposed* to differ (package names, brand names, preference-file names), and classifies
each file so a shared-module migration can be planned and later verified.

  python3 -I tools/android-parity.py                       # markdown summary to stdout
  python3 -I tools/android-parity.py --json out.json       # full per-file data
  python3 -I tools/android-parity.py --diff RELPATH        # normalized unified diff of one file

Classes:
  IDENTICAL   equal after normalization                    -> move to :core as-is
  NEAR        <= 15 changed lines and <= 10% of the file    -> move to :core, lift the differences
                                                               into BrandConfig / flavor flags
  DIVERGED    larger differences                            -> review: merge behind flags, or keep per flavor
  ONLY_CALLME / ONLY_MINGALARPAR                            -> flavor source set (or feature-flagged in core)

Re-run after the migration: the goal is that nothing but genuinely brand-specific files stay per flavor.
"""
import argparse, difflib, json, os, re, sys

# Module directories (the folder that contains src/). Defaults: the original separate projects.
# For TaxiAndroid: PARITY_CALLME=~/Documents/TaxiAndroid/callme PARITY_MING=~/Documents/TaxiAndroid/mingalarpar
CALLME = os.path.expanduser(os.environ.get('PARITY_CALLME', '~/Documents/CallmeTaxi-Test/app'))
MING = os.path.expanduser(os.environ.get('PARITY_MING', '~/Music/Mingalarpar-VPS-Testing/app'))
PKG = {'callme': 'com.christayza.pickuptaxi', 'ming': 'com.chris.mingalarpar'}
PKG_PATH = {k: v.replace('.', '/') for k, v in PKG.items()}

# Things that legitimately differ between brands. Replaced by neutral tokens before comparing.
NORMALIZE = {
    'callme': [(re.escape(PKG['callme']), 'PKG'), (r'CallMeTaxiPrefs|CallmeTaxiPrefs|CALLME_PREFS', 'PREFS'),
               (r'callmetaxi', 'brandlower'), (r'Call ?Me', 'BRAND'), (r'CALLME', 'BRANDUP'),
               (r'callme\.kaitykoko\.net', 'HOST')],
    'ming': [(re.escape(PKG['ming']), 'PKG'), (r'MingalarParTaxiPrefs|MINGALAR_PREFS', 'PREFS'),
             (r'mingalarpar', 'brandlower'), (r'Mingalar ?[Pp]ar', 'BRAND'), (r'MINGALARPAR|MINGALAR', 'BRANDUP'),
             (r'api\.kaitykoko\.net', 'HOST')],
}
ROOTS = [  # (label, callme relative root, mingalarpar relative root)
    ('main', f'src/main/java/{PKG_PATH["callme"]}', f'src/main/java/{PKG_PATH["ming"]}'),
    ('test', f'src/test/java/{PKG_PATH["callme"]}', f'src/test/java/{PKG_PATH["ming"]}'),
    ('res', 'src/main/res', 'src/main/res'),
]
TEXT_EXT = ('.kt', '.xml', '.json', '.txt', '.pro')


def norm(text, brand):
    for pat, rep in NORMALIZE[brand]:
        text = re.sub(pat, rep, text)
    return [l.rstrip() for l in text.splitlines()]


def files(root):
    out = {}
    if not os.path.isdir(root):
        return out
    for d, _, fs in os.walk(root):
        for f in fs:
            p = os.path.join(d, f)
            out[os.path.relpath(p, root)] = p
    return out


def classify(a_lines, b_lines):
    sm = difflib.SequenceMatcher(None, a_lines, b_lines, autojunk=False)
    changed = sum(max(i2 - i1, j2 - j1) for tag, i1, i2, j1, j2 in sm.get_opcodes() if tag != 'equal')
    size = max(len(a_lines), len(b_lines), 1)
    if changed == 0:
        return 'IDENTICAL', 0, size
    if changed <= 15 and changed / size <= 0.10:
        return 'NEAR', changed, size
    return 'DIVERGED', changed, size


def analyze():
    rows = []
    for label, ra, rb in ROOTS:
        fa, fb = files(os.path.join(CALLME, ra)), files(os.path.join(MING, rb))
        for rel in sorted(set(fa) | set(fb)):
            row = {'area': label, 'path': rel}
            if rel not in fb:
                row.update(cls='ONLY_CALLME', lines=_count(fa[rel]))
            elif rel not in fa:
                row.update(cls='ONLY_MINGALARPAR', lines=_count(fb[rel]))
            elif not rel.endswith(TEXT_EXT):
                same = open(fa[rel], 'rb').read() == open(fb[rel], 'rb').read()
                row.update(cls='IDENTICAL' if same else 'DIVERGED', changed=0 if same else -1, lines=0)
            else:
                a = norm(open(fa[rel], encoding='utf-8', errors='replace').read(), 'callme')
                b = norm(open(fb[rel], encoding='utf-8', errors='replace').read(), 'ming')
                cls, changed, size = classify(a, b)
                row.update(cls=cls, changed=changed, lines=size)
            row['module'] = rel.split('/')[0] if '/' in rel else '(root)'
            rows.append(row)
    return rows


def _count(p):
    try:
        return sum(1 for _ in open(p, encoding='utf-8', errors='replace'))
    except OSError:
        return 0


def summary(rows):
    out = ['# Android parity report', '',
           f'Call Me: `{CALLME}`  ·  Mingalarpar: `{MING}`', '']
    for area in ('main', 'test', 'res'):
        sub = [r for r in rows if r['area'] == area]
        out.append(f'## {area} ({len(sub)} files)')
        out.append('| class | files | lines |')
        out.append('|---|---:|---:|')
        for cls in ('IDENTICAL', 'NEAR', 'DIVERGED', 'ONLY_CALLME', 'ONLY_MINGALARPAR'):
            s = [r for r in sub if r['cls'] == cls]
            out.append(f'| {cls} | {len(s)} | {sum(r.get("lines", 0) for r in s):,} |')
        out.append('')
    main = [r for r in rows if r['area'] == 'main']
    out.append('## main: by package (files: identical / near / diverged / only-callme / only-ming)')
    out.append('| package | ident | near | diverged | only C | only M | changed lines |')
    out.append('|---|---:|---:|---:|---:|---:|---:|')
    for mod in sorted({r['module'] for r in main}):
        s = [r for r in main if r['module'] == mod]
        c = lambda k: sum(1 for r in s if r['cls'] == k)
        ch = sum(max(r.get('changed', 0), 0) for r in s)
        out.append(f'| {mod} | {c("IDENTICAL")} | {c("NEAR")} | {c("DIVERGED")} | {c("ONLY_CALLME")} | {c("ONLY_MINGALARPAR")} | {ch:,} |')
    out.append('')
    out.append('## main: 40 most diverged shared files (normalized changed lines)')
    out.append('| file | changed | size |')
    out.append('|---|---:|---:|')
    for r in sorted([r for r in main if r['cls'] == 'DIVERGED'], key=lambda r: -r.get('changed', 0))[:40]:
        out.append(f'| {r["path"]} | {r["changed"]} | {r["lines"]} |')
    return '\n'.join(out) + '\n'


def show_diff(rel):
    for label, ra, rb in ROOTS:
        a, b = os.path.join(CALLME, ra, rel), os.path.join(MING, rb, rel)
        if os.path.isfile(a) and os.path.isfile(b):
            A = norm(open(a, encoding='utf-8').read(), 'callme'); B = norm(open(b, encoding='utf-8').read(), 'ming')
            sys.stdout.writelines(l + '\n' for l in difflib.unified_diff(A, B, f'callme/{rel}', f'mingalarpar/{rel}', lineterm=''))
            return
    sys.exit(f'{rel}: not present in both projects')


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('--json'); ap.add_argument('--diff')
    a = ap.parse_args()
    if a.diff:
        show_diff(a.diff); sys.exit(0)
    rows = analyze()
    if a.json:
        json.dump(rows, open(a.json, 'w'), indent=1)
    sys.stdout.write(summary(rows))
