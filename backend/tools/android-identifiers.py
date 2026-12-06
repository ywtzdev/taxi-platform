#!/usr/bin/env python3
"""Persisted-identifier gate for the Android shared-module migration.

Moving code into :core must not change any identifier that lives on the user's phone or on the server side
of the app's contract. If one changes, users are logged out, lose settings, notification sounds/channels,
scheduled work, cached files, or the backend stops recognising a value. The build/manifest gate
(android-verify.sh) cannot see these, so this script extracts them from source.

Extracted per brand (Kotlin sources + AndroidManifest + res/xml):
  prefs_files      getSharedPreferences("…") / PreferenceManager names / DataStore names
  prefs_keys       getString/putString/getBoolean/… ("KEY") and const vals used as keys (*_KEY, KEY_*, PREF_*)
  channels         NotificationChannel ids, NotificationCompat.Builder(…, "id"), *CHANNEL* consts
  work             enqueueUnique(Periodic)Work names, classes extending (Coroutine)Worker / ListenableWorker
  topics           FirebaseMessaging subscribeToTopic("…")
  files            File(cacheDir/filesDir, "…"), getDir("…"), openFileOutput("…"), createTempFile prefixes
  crash_keys       Crashlytics setCustomKey("…")
  actions          Intent actions / custom broadcast strings ("<pkg>.ACTION…" or "ACTION_…" consts)
  deeplinks        <data android:scheme/host> in the manifest

  capture <brand> <src-dir...>     write docs/android-baseline/identifiers-<brand>.json (run on the ORIGINAL project)
  check   <brand> <src-dir...>     every baseline identifier must still appear as a string literal somewhere in
                                   the given dirs (e.g. TaxiAndroid/core + TaxiAndroid/<brand>); exit 1 if any is missing

  python3 -I tools/android-identifiers.py capture callme ~/Documents/CallmeTaxi-Test/app
  python3 -I tools/android-identifiers.py check callme ~/Documents/TaxiAndroid/core ~/Documents/TaxiAndroid/callme
"""
import json, os, re, sys

BASE = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'docs', 'android-baseline')
S = r'"([^"\\$]{1,120})"'   # a plain string literal without templates
PATTERNS = {
    'prefs_files': [r'getSharedPreferences\(\s*' + S, r'preferencesDataStore\(\s*name\s*=\s*' + S,
                    r'EncryptedSharedPreferences\.create\(\s*(?:[^,]+,\s*)?' + S],
    'prefs_keys': [r'\.(?:get|put)(?:String|Boolean|Int|Long|Float|StringSet)\(\s*' + S, r'\.(?:remove|contains)\(\s*' + S,
                   r'const val\s+\w*(?:_KEY|KEY_\w*|PREF\w*)\s*=\s*' + S],
    'channels': [r'NotificationChannel\(\s*' + S, r'NotificationCompat\.Builder\(\s*[^,()]+,\s*' + S,
                 r'(?:const )?val\s+\w*CHANNEL\w*\s*=\s*' + S, r'NotificationChannelGroup\(\s*' + S],
    'work': [r'enqueueUnique(?:Periodic)?Work\(\s*' + S, r'class\s+(\w+)\s*\([^)]*\)\s*:\s*(?:Coroutine|Listenable)?Worker\('],
    'topics': [r'subscribeToTopic\(\s*' + S, r'unsubscribeFromTopic\(\s*' + S],
    'files': [r'File\(\s*(?:\w+\.)?(?:cacheDir|filesDir|noBackupFilesDir|externalCacheDir)\s*,\s*' + S,
              r'getDir\(\s*' + S, r'openFileOutput\(\s*' + S, r'openFileInput\(\s*' + S, r'createTempFile\(\s*' + S],
    'crash_keys': [r'setCustomKey\(\s*' + S],
    'actions': [r'(?:const )?val\s+\w*ACTION\w*\s*=\s*' + S, r'Intent\(\s*' + S],
    # Any identifier-like string constant (channel ids, reserved payload keys, cache keys, tags…):
    # const val X = "callmetaxi_general_v2". Spaces/sentences excluded; must contain _ . : or -.
    'const_ids': [r'const val\s+\w+\s*=\s*"([A-Za-z0-9_.:\-]*[_.:\-][A-Za-z0-9_.:\-]*)"'],
}
MANIFEST = [('deeplinks', r'android:(?:scheme|host|pathPrefix)="([^"]+)"')]
PKG_RE = re.compile(r'com\.christayza\.pickuptaxi|com\.chris\.mingalarpar')


def walk(dirs, exts):
    for d in dirs:
        for root, sub, fs in os.walk(os.path.expanduser(d)):
            sub[:] = [s for s in sub if s not in ('build', '.gradle', '.kotlin', 'test', 'androidTest')]
            for f in fs:
                if f.endswith(exts):
                    yield os.path.join(root, f)


def extract(dirs):
    found = {k: set() for k in list(PATTERNS) + [m[0] for m in MANIFEST]}
    for p in walk(dirs, ('.kt', '.java')):
        src = open(p, encoding='utf-8', errors='replace').read()
        for cat, pats in PATTERNS.items():
            for pat in pats:
                for m in re.finditer(pat, src):
                    found[cat].add(m.group(1))
    for p in walk(dirs, ('AndroidManifest.xml',)):
        src = open(p, encoding='utf-8', errors='replace').read()
        for cat, pat in MANIFEST:
            found[cat].update(re.findall(pat, src))
    # Intent("...") also matches class-less component strings; keep only action-looking values
    found['actions'] = {a for a in found['actions'] if '.' in a or a.isupper()}
    return {k: sorted(v) for k, v in found.items()}


def corpus(dirs):
    return '\n'.join(open(p, encoding='utf-8', errors='replace').read() for p in walk(dirs, ('.kt', '.java', '.xml')))


def main():
    if len(sys.argv) < 4 or sys.argv[1] not in ('capture', 'check'):
        sys.exit(__doc__)
    mode, brand, dirs = sys.argv[1], sys.argv[2], sys.argv[3:]
    path = os.path.join(BASE, f'identifiers-{brand}.json')
    if mode == 'capture':
        data = extract(dirs)
        os.makedirs(BASE, exist_ok=True)
        json.dump(data, open(path, 'w'), indent=1, ensure_ascii=False)
        print(f'{brand}: ' + ', '.join(f'{k}={len(v)}' for k, v in data.items()) + f'\nbaseline -> {os.path.normpath(path)}')
        return
    base = json.load(open(path))
    text = corpus(dirs)  # an identifier survives if it still starts a string literal ("id", "id${x}", "id_…")
    # Worker class names are checked as identifiers in source (class declarations), not literals.
    src_words = set()
    for p in walk(dirs, ('.kt', '.java')):
        src_words.update(re.findall(r'class\s+(\w+)', open(p, encoding='utf-8', errors='replace').read()))
    now = extract(dirs)
    missing, added = {}, {}
    for cat, vals in base.items():
        miss = [v for v in vals if ('"' + v) not in text and not (cat == 'work' and v in src_words)]
        if miss:
            missing[cat] = miss
        new = sorted(set(now.get(cat, [])) - set(vals))
        if new and cat in ('prefs_files', 'channels', 'work', 'topics', 'files'):
            added[cat] = new
    total = sum(len(v) for v in base.values())
    if added:
        print('NEW persisted identifiers (review: intended?):')
        for c, v in added.items():
            print(f'  {c}: {v}')
    if missing:
        print(f'FAIL: {sum(len(v) for v in missing.values())} of {total} baseline identifiers no longer appear:')
        for c, v in missing.items():
            print(f'  {c}: {v}')
        sys.exit(1)
    print(f'PASS: all {total} persisted identifiers of {brand} still present')


if __name__ == '__main__':
    main()
