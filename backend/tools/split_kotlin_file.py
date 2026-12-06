#!/usr/bin/env python3
"""Split an oversized Kotlin file by moving whole top-level declarations into sibling files.

Behaviour-preserving and mechanical: no statement inside any declaration changes. The only edits are
  * top-level declarations are moved (same package, same imports) into <Base>Sections[N].kt;
  * a top-level `private` declaration referenced across the new file boundary becomes `internal`
    (file-private -> module-visible), because Kotlin `private` top-level means "this file only".
Refuses (exit 2) when a promoted name already exists as a top-level declaration elsewhere in the package.
Usage: split_kotlin_file.py <file.kt> [max_lines_per_file=650]
"""
import os, pathlib, re, sys

path = pathlib.Path(sys.argv[1]); limit = int(sys.argv[2]) if len(sys.argv) > 2 else 650
src = path.read_text()

def code_mask(text):
    """Same-length copy with comments and string contents blanked, so braces/names inside them are ignored."""
    out, i, n = list(text), 0, len(text)
    def blank(a, b):
        for k in range(a, b):
            if out[k] != '\n': out[k] = ' '
    stack = []  # string-template nesting: ('raw'|'str', brace depth at ${)
    depth = 0
    while i < n:
        c = text[i]
        if stack and stack[-1][0] in ('raw', 'str') and stack[-1][1] is None:
            kind = stack[-1][0]
            if kind == 'raw' and text.startswith('"""', i):
                j = i + 3
                while j < n and text[j] == '"': j += 1
                stack.pop(); i = j; continue
            if kind == 'str' and c == '\\': blank(i, i + 2); i += 2; continue
            if kind == 'str' and c == '"': stack.pop(); i += 1; continue
            if text.startswith('${', i): stack[-1] = (kind, depth); depth += 1; i += 2; continue
            if c != '\n': out[i] = ' '
            i += 1; continue
        if text.startswith('//', i):
            j = text.find('\n', i); j = n if j < 0 else j; blank(i, j); i = j; continue
        if text.startswith('/*', i):
            j = text.find('*/', i + 2); j = n if j < 0 else j + 2; blank(i, j); i = j; continue
        if text.startswith('"""', i): stack.append(('raw', None)); i += 3; continue
        if c == '"': stack.append(('str', None)); i += 1; continue
        if c == "'":
            j = i + 1
            while j < n and text[j] != "'":
                j += 2 if text[j] == '\\' else 1
            blank(i + 1, j); i = j + 1; continue
        if c == '{': depth += 1
        elif c == '}':
            depth -= 1
            if stack and stack[-1][1] == depth: stack[-1] = (stack[-1][0], None)
        i += 1
    return ''.join(out)

mask = code_mask(src)
lines, mlines = src.split('\n'), mask.split('\n')
# header = package + imports (+ file annotations) up to the first declaration
h = 0
while h < len(lines) and (not lines[h].strip() or re.match(r'(package|import|@file:)\b', lines[h])): h += 1
header = lines[:h]
# top-level chunk starts: column-0 lines while bracket depth is 0
starts, depth = [], 0
for idx in range(h, len(lines)):
    ml = mlines[idx]
    if depth == 0 and lines[idx][:1] not in ('', ' ', '\t', '}', ')', ']', '.', '?', ':') : starts.append(idx)
    depth += sum(ml.count(c) for c in '{([') - sum(ml.count(c) for c in '})]')
if depth != 0: sys.exit(f'unbalanced brackets in {path}')
chunks = []
for a, b in zip(starts, starts[1:] + [len(lines)]): chunks.append([a, b])
# attach leading comment/annotation-only chunks (comments are blank in the mask) to the next declaration
merged, pending = [], None
for a, b in chunks:
    if all(not m.strip() or m.lstrip().startswith('@') for m in mlines[a:b]):
        pending = a if pending is None else pending; continue
    merged.append((a if pending is None else pending, b)); pending = None
if pending is not None:
    if merged: merged[-1] = (merged[-1][0], len(lines))
decls = merged


NAME = re.compile(r'^(?:@\S+(?:\([^)]*\))?\s*)*((?:private|internal|public|inline|suspend|data|enum|sealed|value|abstract|open|const|annotation|operator|infix|tailrec|override|lateinit)\s+)*'
                  r'(fun|val|var|class|object|interface|typealias)\s+(?:<[^>]*>\s*)?(?:[\w<>?,. ]+\.)?(\w+)', re.S)
def info(a, b):
    text = '\n'.join(mlines[a:b]).strip()
    m = NAME.match(re.sub(r'\s+', ' ', text))
    name = m.group(3) if m else None
    private = bool(re.search(r'(^|\s)private\s', re.sub(r'@\S+(\([^)]*\))?', '', text.split('{')[0].split('=')[0])))
    public_api = not private and not re.search(r'(^|\s)internal\s', text.split('{')[0])
    return name, private, public_api
items = [(a, b) + info(a, b) for a, b in decls]
total = len(lines)
if total <= limit + 80: sys.exit(f'{path.name}: {total} lines, nothing to do')
# keep public API (and anything unnamed) in the original; move private/internal declarations, last ones first
# MOVE_PUBLIC=1: public declarations may move too (same package, so callers are unchanged); the file's
# namesake declaration always stays.
stays = (lambda it: it[2] is None or it[2] == path.stem) if os.environ.get('MOVE_PUBLIC') == '1' else (lambda it: it[4] or it[2] is None)
keep = [it for it in items if stays(it)]
movable = [it for it in items if not stays(it)]
size = lambda its: sum(b - a for a, b, *_ in its)
parts, current = [], []
kept_size = len(lines)
for it in reversed(movable):
    if kept_size <= limit: keep.append(it); continue
    if current and size(current) + (it[1] - it[0]) > limit: parts.insert(0, current); current = []
    current.insert(0, it); kept_size -= it[1] - it[0]
if current: parts.insert(0, current)
keep.sort()
if not parts: sys.exit(f'{path.name}: could not split')
groups = [keep] + parts
group_of = {}
for g, its in enumerate(groups):
    for it in its:
        if it[2]: group_of.setdefault(it[2], set()).add(g)
promote = set()
for g, its in enumerate(groups):
    text = '\n'.join('\n'.join(mlines[a:b]) for a, b, *_ in its)
    for name, gs in group_of.items():
        if gs - {g} and re.search(r'\b' + re.escape(name) + r'\b', text) and g not in gs:
            promote.add(name)
priv_names = {it[2] for it in items if it[3]}
promote &= priv_names
# refuse if a promoted name is declared at top level in another file of the same package
pkg = next((l for l in header if l.startswith('package ')), None)
DECL = r'^(?:@\S+\s+)*(?:(?:private|internal|public|inline|suspend|data|enum|sealed|const)\s+)*(?:fun|val|var|class|object|interface|typealias)\s+(?:<[^>]*>\s*)?(?:[\w<>?,. ]+\.)?'
for other in path.parent.glob('*.kt'):
    ot = other.read_text()
    if other == path or (pkg and pkg not in ot): continue
    for name in sorted(promote):
        if re.search(DECL + re.escape(name) + r'\b', ot, re.M):
            print(f'REFUSE {path.name}: {name} also declared in {other.name}'); sys.exit(2)
def render(its):
    out = []
    for a, b, name, private, _ in its:
        block = lines[a:b]
        if name in promote:
            for k, l in enumerate(block):
                if l.startswith('private '): block[k] = 'internal ' + l[len('private '):]; break
                if l.strip() and not l.lstrip().startswith(('@', '//', '/*', '*')): break
        while block and not block[-1].strip(): block = block[:-1]
        out.append('\n'.join(block))
    return out
base = path.stem
body = render(groups[0])
path.write_text('\n'.join(header).rstrip() + '\n\n' + '\n\n'.join(body) + '\n')
names = []
for k, its in enumerate(groups[1:], 1):
    target = path.with_name(f'{base}Sections{"" if len(groups) == 2 else k}.kt')
    if target.exists(): sys.exit(f'{target.name} already exists')
    target.write_text('\n'.join(header).rstrip() + '\n\n' + '\n\n'.join(render(its)) + '\n')
    names.append(f'{target.name}({sum(b - a for a, b, *_ in its)})')
print(f'{path.name}: {total} -> {len(path.read_text().splitlines())} lines; new: {", ".join(names)}; promoted private->internal: {sorted(promote)}')
