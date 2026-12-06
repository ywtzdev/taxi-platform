// Call Me Console - single-file UI (no external libraries; CSP allows only this origin).
'use strict';
(() => {
  const CONSOLE_PATH = new URL(document.currentScript.src).pathname.replace(/\/app\.js$/, '');
  const CONSOLE_TITLE = document.title;
  const CONSOLE_INITIALS = CONSOLE_TITLE.startsWith('Mingalarpar') ? 'MP' : 'CM';
  // ------------------------------------------------------------------ helpers
  const $app = document.getElementById('app');
  const h = (tag, attrs, ...kids) => {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v == null || v === false) continue;
      if (k === 'class') el.className = v;
      else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
      else if (k === 'html') el.innerHTML = v;
      else if (k === 'value') el.value = v;
      else if (k === 'checked') el.checked = !!v;
      else if (k === 'style') el.style.cssText = v; // CSSOM: allowed by the strict CSP (style attributes are not)
      else el.setAttribute(k, v === true ? '' : v);
    }
    for (const kid of kids.flat(Infinity)) if (kid != null && kid !== false) el.append(kid.nodeType ? kid : document.createTextNode(String(kid)));
    return el;
  };
  const fmtNum = (n) => Number(n || 0).toLocaleString('en-US');
  const fmtBytes = (b) => { b = Number(b || 0); const u = ['B', 'KB', 'MB', 'GB', 'TB']; let i = 0; while (b >= 1024 && i < u.length - 1) { b /= 1024; i++; } return `${b.toFixed(i ? 1 : 0)} ${u[i]}`; };
  const MM = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Yangon', year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
  const fmtTime = (v) => { const d = new Date(v); return Number.isNaN(d.getTime()) ? String(v) : MM.format(d); };
  const isEpochMs = (k, v) => typeof v === 'number' && v > 1_000_000_000_000 && v < 5_000_000_000_000;
  const toast = (msg, kind = '') => {
    const t = h('div', { class: 'toast ' + kind }, msg);
    document.getElementById('toasts').append(t);
    setTimeout(() => t.remove(), kind === 'err' ? 7000 : 3500);
  };
  const sha256 = async (s) => [...new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(s)))].map((b) => b.toString(16).padStart(2, '0')).join('');
  const copy = async (text) => { try { await navigator.clipboard.writeText(text); toast('Copied'); } catch { toast('Copy failed', 'err'); } };
  const store = {
    get(k, d) { try { const v = localStorage.getItem('cmc.' + k); return v == null ? d : JSON.parse(v); } catch { return d; } },
    set(k, v) { try { localStorage.setItem('cmc.' + k, JSON.stringify(v)); } catch { /* private mode */ } },
  };
  const SENSITIVE = new Set(['passcode', 'fcmToken', 'currentDeviceId', 'sessionToken', 'tokenHash', 'passcodeProof']);
  const MONEY = /^(balance|cashWallet|walletBalance|customerTripBalance|amount|commission|.*Balance)$/;

  async function api(path, opts = {}) {
    const init = { method: opts.method || 'GET', headers: { 'X-Console': '1' }, credentials: 'same-origin' };
    if (opts.body !== undefined) { init.headers['content-type'] = 'application/json'; init.body = JSON.stringify(opts.body); }
    const r = await fetch(CONSOLE_PATH + '/api' + path, init);
    let data = null;
    try { data = await r.json(); } catch { /* empty */ }
    if (r.status === 401 && !path.startsWith('/login')) { state.authed = false; renderLogin(); throw new Error('Signed out'); }
    if (!r.ok) throw new Error(data?.message || `Error ${r.status}`);
    return data;
  }

  function modal({ title, text, body, okText = 'OK', danger = false, onOk }) {
    return new Promise((resolve) => {
      const close = (v) => { wrap.remove(); resolve(v); };
      const ok = h('button', { class: 'btn ' + (danger ? 'danger solid' : 'primary'), type: 'submit' }, okText);
      const form = h('form', { class: 'modal', onsubmit: async (e) => {
        e.preventDefault(); ok.disabled = true;
        try { const v = onOk ? await onOk() : true; if (v !== false) close(v); } catch (err) { toast(err.message, 'err'); } finally { ok.disabled = false; }
      } }, h('h3', {}, title), text ? h('p', {}, text) : null, body || null,
      h('div', { class: 'acts' }, h('button', { class: 'btn', type: 'button', onclick: () => close(null) }, 'Cancel'), ok));
      const wrap = h('div', { class: 'modalwrap', onclick: (e) => { if (e.target === wrap) close(null); } }, form);
      document.body.append(wrap);
      (form.querySelector('input,textarea') || ok).focus();
    });
  }

  // ------------------------------------------------------------------ state + routing
  const state = { authed: false, overview: null, schema: {}, sideFilter: '' };
  const route = () => (location.hash.replace(/^#\/?/, '') || '').split('/').map(decodeURIComponent);
  window.addEventListener('hashchange', () => render());

  async function boot() {
    const saved = store.get('theme', '');
    if (saved) document.documentElement.dataset.theme = saved;
    try { state.authed = !!(await api('/me')).authed; } catch { state.authed = false; }
    if (!state.authed) return renderLogin();
    await loadOverview();
    render();
  }
  async function loadOverview() { state.overview = await api('/overview'); }
  async function schemaOf(c) { return (state.schema[c] ??= await api('/collections/' + encodeURIComponent(c))); }

  // ------------------------------------------------------------------ login
  function renderLogin() {
    const err = h('div', { class: 'err' });
    const pw = h('input', { class: 'input', type: 'password', placeholder: 'Console password', autocomplete: 'current-password', required: true });
    const btn = h('button', { class: 'btn primary', type: 'submit' }, 'Sign in');
    $app.replaceChildren(h('div', { class: 'login' }, h('form', { onsubmit: async (e) => {
      e.preventDefault(); btn.disabled = true; err.textContent = '';
      try { await api('/login', { method: 'POST', body: { password: pw.value } }); state.authed = true; await loadOverview(); render(); }
      catch (x) { err.textContent = x.message; pw.select(); }
      finally { btn.disabled = false; }
    } }, h('div', { class: 'brandrow' }, h('div', { class: 'logo' }, CONSOLE_INITIALS), CONSOLE_TITLE),
    h('div', { class: 'muted' }, location.host + CONSOLE_PATH), pw, btn, err)));
    pw.focus();
  }

  // ------------------------------------------------------------------ shell
  function shell(active, content) {
    const ov = state.overview || { collections: [], buckets: [] };
    const listBox = h('div', { class: 'nav' });
    const fill = () => {
      const q = state.sideFilter.toLowerCase();
      listBox.replaceChildren(...ov.collections.filter((c) => !q || c.id.toLowerCase().includes(q)).map((c) =>
        h('a', { href: '#/c/' + encodeURIComponent(c.id), class: active === 'c:' + c.id ? 'active' : '' }, c.id, h('span', { class: 'count' }, fmtNum(c.rows)))));
    };
    fill();
    const shellEl = h('div', { class: 'shell' },
      h('aside', { class: 'side' },
        h('div', { class: 'brand' }, h('div', { class: 'logo' }, CONSOLE_INITIALS), h('div', {}, CONSOLE_TITLE, h('small', {}, ov.databaseName || location.host))),
        h('div', { class: 'nav' },
          h('a', { href: '#/', class: active === 'home' ? 'active' : '' }, '◎  Overview'),
          h('a', { href: '#/sql', class: active === 'sql' ? 'active' : '' }, '⌘  SQL query'),
          h('a', { href: '#/activity', class: active === 'activity' ? 'active' : '' }, '↺  Activity log'),
          h('div', { class: 'navhead' }, 'Storage'),
          ov.buckets.map((b) => h('a', { href: '#/storage/' + encodeURIComponent(b.id), class: active === 's:' + b.id ? 'active' : '' }, '▣  ' + b.id, h('span', { class: 'count' }, fmtNum(b.files)))),
          h('div', { class: 'navhead' }, 'Collections')),
        h('div', { class: 'filterbox' }, h('input', { placeholder: 'Filter collections…', value: state.sideFilter, oninput: (e) => { state.sideFilter = e.target.value; fill(); } })),
        h('div', { class: 'collections' }, listBox),
        h('div', { class: 'foot' },
          h('button', { title: 'Light / dark', onclick: () => { const cur = document.documentElement.dataset.theme; const next = cur === 'dark' ? 'light' : cur === 'light' ? '' : 'dark'; if (next) document.documentElement.dataset.theme = next; else delete document.documentElement.dataset.theme; store.set('theme', next); toast('Theme: ' + (next || 'system')); } }, '◐ Theme'),
          h('button', { onclick: async () => { await api('/logout', { method: 'POST' }).catch(() => {}); state.authed = false; renderLogin(); } }, '⎋ Sign out'))),
      h('main', { class: 'main', onclick: (e) => { if (e.target.closest('a')) shellEl.classList.remove('open'); } },
        h('div', { class: 'page' }, h('button', { class: 'btn small hamb', onclick: () => shellEl.classList.toggle('open') }, '☰ Menu'), content)));
    shellEl.querySelector('.side').addEventListener('click', (e) => { if (e.target.closest('a')) shellEl.classList.remove('open'); });
    $app.replaceChildren(shellEl);
  }

  async function render() {
    if (!state.authed) return renderLogin();
    const [a, b, c] = route();
    try {
      if (a === 'c' && b) return await renderCollection(b, c === 'schema' ? 'schema' : c === 'activity' ? 'activity' : 'docs');
      if (a === 'storage' && b) return await renderStorage(b);
      if (a === 'sql') return renderSql();
      if (a === 'activity') return await renderActivity();
      return renderHome();
    } catch (e) { if (e.message !== 'Signed out') shell('', h('div', { class: 'dangerbox' }, e.message)); }
  }

  // ------------------------------------------------------------------ overview
  function renderHome() {
    const ov = state.overview;
    const rows = ov.collections.reduce((s, c) => s + c.rows, 0), files = ov.buckets.reduce((s, b) => s + b.files, 0);
    const found = h('div');
    const q = h('input', { class: 'input', placeholder: 'Phone, user ID or name…', style: 'flex:1' });
    const find = async (e) => {
      e.preventDefault();
      const v = q.value.trim(); if (!v) return;
      found.replaceChildren(h('div', { class: 'muted' }, 'Searching…'));
      const parts = [];
      for (const c of ['UserAccount', 'Customer', 'DriverProfile']) {
        if (!ov.collections.some((x) => x.id === c)) continue;
        const r = await api(`/collections/${c}/documents?limit=20&search=${encodeURIComponent(v)}`).catch(() => ({ documents: [] }));
        for (const d of r.documents) parts.push([c, d]);
      }
      found.replaceChildren(parts.length ? h('div', { class: 'tablewrap' }, h('table', { class: 'grid' },
        h('thead', {}, h('tr', {}, ['Collection', 'Name', 'Phone', 'User ID', 'Role', 'Document ID'].map((x) => h('th', {}, x)))),
        h('tbody', {}, parts.map(([c, d]) => h('tr', { onclick: () => openDoc(c, d.$id, () => {}) },
          h('td', {}, h('span', { class: 'pill' }, c)), h('td', {}, d.name ?? ''), h('td', {}, d.phone ?? ''), h('td', {}, d.userId ?? ''),
          h('td', {}, d.role ? h('span', { class: 'pill accent' }, d.role) : ''), h('td', { class: 'idv' }, d.$id))))))
        : h('div', { class: 'empty' }, 'No account matches “' + v + '”'));
    };
    const top = [...ov.collections].sort((x, y) => y.bytes - x.bytes);
    shell('home', [
      h('h1', {}, 'Overview'),
      h('div', { class: 'cards' },
        card('Database size', fmtBytes(ov.databaseBytes)), card('Collections', fmtNum(ov.collections.length)),
        card('Documents (approx.)', fmtNum(rows)), card('Stored files', fmtNum(files) + ' · ' + fmtBytes(ov.buckets.reduce((s, b) => s + b.bytes, 0)))),
      h('h2', {}, 'Find an account'),
      h('form', { class: 'toolbar', onsubmit: find }, q, h('button', { class: 'btn primary' }, 'Search'),
        h('a', { class: 'btn', href: '#/sql', onclick: () => store.set('sqlDraft', PRESETS[0].sql) }, 'All SuperAdmin / Admin accounts')),
      found,
      h('h2', {}, 'Collections'),
      h('div', { class: 'tablewrap' }, h('table', { class: 'grid' },
        h('thead', {}, h('tr', {}, h('th', {}, 'Collection'), h('th', { class: 'num' }, 'Documents'), h('th', { class: 'num' }, 'Attributes'), h('th', { class: 'num' }, 'Size'))),
        h('tbody', {}, top.map((c) => h('tr', { onclick: () => { location.hash = '#/c/' + encodeURIComponent(c.id); } },
          h('td', {}, h('b', {}, c.id)), h('td', { class: 'num' }, fmtNum(c.rows)), h('td', { class: 'num' }, c.attributes), h('td', { class: 'num' }, fmtBytes(c.bytes))))))),
    ]);
    q.focus();
  }
  const card = (k, v) => h('div', { class: 'card' }, h('div', { class: 'k' }, k), h('div', { class: 'v' }, v));

  // ------------------------------------------------------------------ collection
  const METHODS = [['equal', '='], ['notEqual', '≠'], ['contains', 'contains'], ['startsWith', 'starts with'], ['endsWith', 'ends with'],
    ['greaterThan', '>'], ['greaterThanEqual', '≥'], ['lessThan', '<'], ['lessThanEqual', '≤'], ['between', 'between'], ['isNull', 'is empty (null)'], ['isNotNull', 'is not null']];

  async function renderCollection(c, tab) {
    const schema = await schemaOf(c);
    const attrs = schema.attributes;
    const tabs = h('div', { class: 'tabs' },
      h('a', { href: '#/c/' + encodeURIComponent(c), class: tab === 'docs' ? 'active' : '' }, 'Documents'),
      h('a', { href: `#/c/${encodeURIComponent(c)}/schema`, class: tab === 'schema' ? 'active' : '' }, 'Attributes & indexes'),
      h('a', { href: `#/c/${encodeURIComponent(c)}/activity`, class: tab === 'activity' ? 'active' : '' }, 'Activity'));
    const head = [h('div', { class: 'crumbs' }, h('a', { href: '#/' }, 'Database'), ' / Collections'), h('h1', {}, c), tabs];
    if (tab === 'schema') return shell('c:' + c, [...head, schemaView(schema)]);
    if (tab === 'activity') return shell('c:' + c, [...head, await activityTable({ collection: c })]);

    const key = 'view.' + c;
    const view = Object.assign({ search: '', filters: [], sort: '$createdAt', dir: 'desc', limit: 25, offset: 0, hidden: null }, store.get(key, {}));
    if (!view.hidden) view.hidden = attrs.length > 9 ? attrs.slice(9).map((a) => a.key) : [];
    const save = () => store.set(key, { ...view, offset: 0 });
    const selected = new Set();
    let docs = [];

    const tableBox = h('div');
    const pager = h('div', { class: 'pager' });
    const bulkBtn = h('button', { class: 'btn danger', style: 'display:none', onclick: async () => {
      const ids = [...selected];
      const ok = await modal({ title: `Delete ${ids.length} documents?`, text: 'This cannot be undone. Database events fire for each one (like the app).', okText: 'Delete', danger: true,
        onOk: () => api(`/collections/${encodeURIComponent(c)}/bulk-delete`, { method: 'POST', body: { ids } }) });
      if (ok) { toast(`Deleted ${ok.deleted}`, 'ok'); selected.clear(); load(); }
    } });
    const syncBulk = () => { bulkBtn.style.display = selected.size ? '' : 'none'; bulkBtn.textContent = `Delete ${selected.size} selected`; };

    const columns = () => [{ key: '$id' }, ...attrs.filter((a) => !view.hidden.includes(a.key)), { key: '$createdAt', type: 'datetime' }, { key: '$updatedAt', type: 'datetime' }];
    const qs = () => {
      const p = new URLSearchParams({ limit: view.limit, offset: view.offset, sort: view.sort, dir: view.dir });
      if (view.search) p.set('search', view.search);
      const f = view.filters.filter((x) => x.attribute && x.method);
      if (f.length) p.set('filters', JSON.stringify(f));
      return p.toString();
    };
    async function load() {
      tableBox.replaceChildren(h('div', { class: 'empty' }, 'Loading…'));
      let r;
      try { r = await api(`/collections/${encodeURIComponent(c)}/documents?${qs()}`); }
      catch (e) { tableBox.replaceChildren(h('div', { class: 'dangerbox' }, e.message)); pager.replaceChildren(); return; }
      docs = r.documents;
      const cols = columns();
      const all = h('input', { type: 'checkbox', onclick: (e) => { e.stopPropagation(); for (const d of docs) e.target.checked ? selected.add(d.$id) : selected.delete(d.$id); syncBulk(); load2(); } });
      const load2 = () => tableBox.querySelectorAll('tbody tr').forEach((tr, i) => { const on = selected.has(docs[i].$id); tr.classList.toggle('selected', on); tr.querySelector('input').checked = on; });
      tableBox.replaceChildren(docs.length ? h('div', { class: 'tablewrap' }, h('table', { class: 'grid' },
        h('thead', {}, h('tr', {}, h('th', { class: 'chk' }, all), cols.map((col) => h('th', { class: 'sortable', title: col.type ? `${col.type}${col.array ? '[]' : ''}` : '', onclick: () => {
          if (view.sort === col.key) view.dir = view.dir === 'asc' ? 'desc' : 'asc'; else { view.sort = col.key; view.dir = 'desc'; }
          view.offset = 0; save(); load();
        } }, col.key, view.sort === col.key ? h('span', { class: 'arrow' }, view.dir === 'asc' ? '↑' : '↓') : null)))),
        h('tbody', {}, docs.map((d) => h('tr', { onclick: () => openDoc(c, d.$id, load) },
          h('td', { class: 'chk', onclick: (e) => e.stopPropagation() }, h('input', { type: 'checkbox', checked: selected.has(d.$id), onchange: (e) => { e.target.checked ? selected.add(d.$id) : selected.delete(d.$id); syncBulk(); load2(); } })),
          cols.map((col) => cellOf(col, d[col.key])))))))
        : h('div', { class: 'panel empty' }, view.search || view.filters.length ? 'No documents match these filters.' : 'This collection is empty.'));
      const from = r.total ? view.offset + 1 : 0, to = view.offset + docs.length;
      pager.replaceChildren(
        h('span', {}, `${fmtNum(from)}–${fmtNum(to)} of ${fmtNum(r.total)}${r.totalCapped ? '+' : ''}`),
        h('select', { class: 'input', onchange: (e) => { view.limit = Number(e.target.value); view.offset = 0; save(); load(); } },
          [25, 50, 100, 200].map((n) => h('option', { value: n, selected: n === view.limit ? 'selected' : null }, n + ' / page'))),
        h('button', { class: 'btn small', disabled: view.offset === 0, onclick: () => { view.offset = Math.max(0, view.offset - view.limit); load(); } }, '‹ Prev'),
        h('button', { class: 'btn small', disabled: to >= r.total, onclick: () => { view.offset += view.limit; load(); } }, 'Next ›'));
    }

    // filters
    const filterBox = h('div', { class: 'filters' });
    const drawFilters = () => {
      filterBox.replaceChildren(...view.filters.map((f, i) => {
        const attrSel = h('select', { class: 'input', onchange: (e) => { f.attribute = e.target.value; } },
          ['$id', ...attrs.map((a) => a.key), '$createdAt', '$updatedAt'].map((k) => h('option', { value: k, selected: k === f.attribute ? 'selected' : null }, k)));
        const methodSel = h('select', { class: 'input', onchange: (e) => { f.method = e.target.value; drawFilters(); } },
          METHODS.map(([m, label]) => h('option', { value: m, selected: m === f.method ? 'selected' : null }, label)));
        const needs = !['isNull', 'isNotNull'].includes(f.method);
        return h('div', { class: 'filter' }, attrSel, methodSel,
          needs ? h('input', { class: 'input', placeholder: f.method === 'equal' ? 'value (a,b,c = any of)' : 'value', value: f.value ?? '', oninput: (e) => { f.value = e.target.value; } }) : null,
          f.method === 'between' ? h('input', { class: 'input', placeholder: 'and', value: f.value2 ?? '', oninput: (e) => { f.value2 = e.target.value; } }) : null,
          h('button', { class: 'btn small primary', onclick: () => { view.offset = 0; save(); load(); } }, 'Apply'),
          h('button', { class: 'btn small ghost', title: 'Remove', onclick: () => { view.filters.splice(i, 1); drawFilters(); view.offset = 0; save(); load(); } }, '✕'));
      }));
    };
    drawFilters();

    // column chooser
    const colMenu = h('div', { class: 'menuhost' });
    const colBtn = h('button', { class: 'btn', onclick: (e) => {
      e.stopPropagation();
      if (colMenu.querySelector('.menu')) { colMenu.querySelector('.menu').remove(); return; }
      const menu = h('div', { class: 'menu', onclick: (ev) => ev.stopPropagation() }, attrs.map((a) => h('label', {},
        h('input', { type: 'checkbox', checked: !view.hidden.includes(a.key), onchange: (ev) => {
          view.hidden = ev.target.checked ? view.hidden.filter((k) => k !== a.key) : [...view.hidden, a.key]; save(); load();
        } }), a.key, h('span', { class: 'muted', style: 'margin-left:auto;font-size:11px' }, a.type))));
      colMenu.append(menu);
      setTimeout(() => document.addEventListener('click', () => menu.remove(), { once: true }));
    } }, '☷ Columns');
    colMenu.prepend(colBtn);

    const searchIn = h('input', { class: 'input', placeholder: 'Search ID and text fields…', value: view.search });
    let t = null;
    searchIn.addEventListener('input', () => { clearTimeout(t); t = setTimeout(() => { view.search = searchIn.value.trim(); view.offset = 0; save(); load(); }, 350); });

    const exportUrl = (fmt) => { const p = new URLSearchParams(qs()); p.delete('limit'); p.delete('offset'); p.set('format', fmt); return `${CONSOLE_PATH}/api/collections/${encodeURIComponent(c)}/export?${p}`; };
    shell('c:' + c, [...head,
      h('div', { class: 'toolbar' },
        h('div', { class: 'search' }, searchIn),
        h('button', { class: 'btn', onclick: () => { view.filters.push({ attribute: attrs[0]?.key || '$id', method: 'equal', value: '' }); drawFilters(); } }, '⧩ Filter'),
        colMenu, bulkBtn, h('div', { class: 'grow' }),
        h('a', { class: 'btn', href: exportUrl('csv') }, '⇩ CSV'), h('a', { class: 'btn', href: exportUrl('json') }, '⇩ JSON'),
        h('button', { class: 'btn', title: 'Reload', onclick: () => load() }, '⟳'),
        h('button', { class: 'btn primary', onclick: () => openDoc(c, null, load) }, '＋ Create document')),
      filterBox, tableBox, pager]);
    searchIn.focus();
    load();
  }

  function cellOf(col, v) {
    if (col.key === '$id') return h('td', { class: 'idv' }, v);
    if (v === null || v === undefined) return h('td', {}, h('span', { class: 'nullv' }, 'NULL'));
    if (SENSITIVE.has(col.key)) return h('td', {}, h('span', { class: 'masked' }, v ? '••••••' : ''));
    if (col.type === 'boolean') return h('td', {}, h('span', { class: 'pill ' + v }, String(v)));
    if (col.type === 'datetime' || col.key.startsWith('$')) return h('td', { title: v }, fmtTime(v));
    if (Array.isArray(v)) return h('td', { title: JSON.stringify(v) }, `[${v.length}] ` + JSON.stringify(v).slice(0, 60));
    if (typeof v === 'number') return h('td', { class: 'num', title: isEpochMs(col.key, v) ? fmtTime(v) : '' }, isEpochMs(col.key, v) ? fmtTime(v) : fmtNum(v));
    const s = String(v);
    if (col.key === 'role' && s) return h('td', {}, h('span', { class: 'pill accent' }, s));
    return h('td', { title: s.length > 40 ? s.slice(0, 500) : '' }, s.length > 80 ? s.slice(0, 80) + '…' : s);
  }

  function schemaView(schema) {
    return h('div', {},
      h('div', { class: 'tablewrap' }, h('table', { class: 'grid' },
        h('thead', {}, h('tr', {}, ['Key', 'Type', 'Size / range', 'Required', 'Array', 'Default'].map((x) => h('th', {}, x)))),
        h('tbody', {}, schema.attributes.map((a) => h('tr', { class: 'static' }, h('td', {}, h('b', {}, a.key)),
          h('td', {}, a.type + (a.format ? ` (${a.format})` : '')),
          h('td', {}, a.size ? fmtNum(a.size) : a.min != null || a.max != null ? `${a.min ?? ''} … ${a.max ?? ''}` : a.elements ? a.elements.join(', ') : ''),
          h('td', {}, a.required ? 'yes' : ''), h('td', {}, a.array ? 'yes' : ''), h('td', { class: 'mono' }, a.default == null ? '' : JSON.stringify(a.default))))))),
      h('h2', {}, 'Indexes'),
      schema.indexes.length ? h('div', { class: 'tablewrap' }, h('table', { class: 'grid' },
        h('thead', {}, h('tr', {}, ['Key', 'Type', 'Attributes'].map((x) => h('th', {}, x)))),
        h('tbody', {}, schema.indexes.map((x) => h('tr', { class: 'static' }, h('td', {}, x.key), h('td', {}, x.type), h('td', {}, (x.attributes || []).join(', '))))))) : h('div', { class: 'muted' }, 'No indexes'),
      h('p', { class: 'muted' }, 'Changing attributes is done with a database migration (it must also change the app), not from the console.'));
  }

  // ------------------------------------------------------------------ document drawer
  async function openDoc(c, id, onChange) {
    const schema = await schemaOf(c);
    let doc = null, history = [];
    if (id) ({ document: doc, history } = await api(`/collections/${encodeURIComponent(c)}/documents/${encodeURIComponent(id)}`));
    const values = {}, changed = new Set(), fields = {};
    let tab = 'form';
    const body = h('div', { class: 'body' });
    const status = h('div', { class: 'grow' });
    const saveBtn = h('button', { class: 'btn primary', onclick: () => save() }, id ? 'Save changes' : 'Create');
    const idInput = h('input', { class: 'input mono', placeholder: 'leave empty = unique ID' });
    const close = () => { wrap.remove(); document.removeEventListener('keydown', onKey); };
    const onKey = (e) => { if (e.key === 'Escape' && !document.querySelector('.modalwrap')) close(); if ((e.ctrlKey || e.metaKey) && e.key === 's') { e.preventDefault(); save(); } };
    document.addEventListener('keydown', onKey);

    const mark = (k, v) => {
      values[k] = v;
      const same = doc ? JSON.stringify(doc[k] ?? null) === JSON.stringify(v ?? null) : false;
      if (same) changed.delete(k); else changed.add(k);
      fields[k]?.classList.toggle('changed', !same && !!doc);
      status.textContent = doc ? (changed.size ? `${changed.size} unsaved change${changed.size > 1 ? 's' : ''}` : 'No changes') : '';
      const money = [...changed].filter((x) => MONEY.test(x));
      moneyWarn.style.display = money.length && doc ? '' : 'none';
    };
    const moneyWarn = h('div', { class: 'warnbox', style: 'display:none' }, '⚠ Money field changed directly: no ledger / history row is written. For real top-ups or refunds use the app (Finance) so the records stay correct.');

    function control(a, v = doc ? doc[a.key] : (a.default ?? null)) {
      const k = a.key;
      values[k] = v;
      const nullable = !a.required;
      const nullChk = nullable ? h('label', { class: 'switch muted', title: 'Set NULL' }, h('input', { type: 'checkbox', checked: v === null, onchange: (e) => { inputEl.disabled = e.target.checked; mark(k, e.target.checked ? null : read()); } }), 'null') : null;
      let inputEl, read;
      if (a.array) {
        inputEl = h('textarea', { class: 'input', rows: 3, value: v == null ? '[]' : JSON.stringify(v, null, 1) });
        read = () => { try { const x = JSON.parse(inputEl.value || '[]'); if (!Array.isArray(x)) throw 0; inputEl.style.borderColor = ''; return x; } catch { inputEl.style.borderColor = 'var(--danger)'; return values[k]; } };
      } else if (a.type === 'boolean') {
        inputEl = h('input', { type: 'checkbox', checked: !!v });
        read = () => inputEl.checked;
        inputEl = h('label', { class: 'switch' }, inputEl, h('span', {}, v ? 'true' : 'false'));
        const box = inputEl.querySelector('input');
        box.addEventListener('change', () => { inputEl.querySelector('span').textContent = String(box.checked); mark(k, box.checked); });
        read = () => box.checked;
      } else if (a.format === 'enum' && a.elements) {
        inputEl = h('select', { class: 'input' }, a.elements.map((x) => h('option', { value: x, selected: x === v ? 'selected' : null }, x)));
        read = () => inputEl.value;
      } else if (['integer', 'bigint', 'double', 'float'].includes(a.type)) {
        inputEl = h('input', { class: 'input mono', type: 'text', inputmode: 'decimal', value: v ?? '' });
        read = () => { const s = inputEl.value.trim(); if (s === '') return a.required ? 0 : null; const n = Number(s.replace(/,/g, '')); const okn = ['integer', 'bigint'].includes(a.type) ? Number.isInteger(n) : Number.isFinite(n); inputEl.style.borderColor = okn ? '' : 'var(--danger)'; return okn ? n : values[k]; };
      } else if (a.type === 'string' && (a.size || 0) > 300 && !SENSITIVE.has(k)) {
        inputEl = h('textarea', { class: 'input', rows: Math.min(10, Math.max(2, Math.ceil(String(v ?? '').length / 80))), value: v ?? '' });
        read = () => inputEl.value;
      } else {
        inputEl = h('input', { class: 'input' + (a.type === 'datetime' ? ' mono' : ''), value: v ?? '', placeholder: a.type === 'datetime' ? '2026-11-04T10:00:00.000+00:00' : '' });
        read = () => inputEl.value;
      }
      if (v === null && nullable && a.type !== 'boolean') inputEl.disabled = true;
      if (!inputEl.querySelector) { /* text node never */ }
      const target = inputEl.tagName === 'LABEL' ? null : inputEl;
      if (target) target.addEventListener('input', () => { const hint = hintFor(a, read()); hintEl.textContent = hint; mark(k, read()); });
      if (inputEl.tagName === 'SELECT') inputEl.addEventListener('change', () => mark(k, read()));
      let hintText = hintFor(a, v);
      let extra = null;
      if (k === 'passcode' && !doc && (c === 'UserAccount' || c === 'Customer')) {
        hintText = 'Type the passcode digits - it is stored hashed, like the app does.';
      } else if (k === 'passcode' && doc && (c === 'UserAccount' || c === 'Customer')) {
        if (target) { target.type = 'password'; target.readOnly = true; }
        extra = h('button', { class: 'btn small', type: 'button', onclick: () => setPasscode(c, doc, () => onChange && onChange()) }, '🔑 Set new passcode');
      } else if (SENSITIVE.has(k) && target) {
        target.type = 'password';
        extra = h('button', { class: 'btn small ghost', type: 'button', onclick: (e) => { target.type = target.type === 'password' ? 'text' : 'password'; e.target.textContent = target.type === 'password' ? 'Show' : 'Hide'; } }, 'Show');
      }
      const hintEl = h('div', { class: 'hint' }, hintText);
      const f = h('div', { class: 'field' }, h('label', {}, k, h('small', {}, `${a.type}${a.array ? '[]' : ''}${a.size ? ' · ' + fmtNum(a.size) : ''}${a.required ? ' · required' : ''}`)),
        h('div', { class: 'ctl' }, h('div', { class: 'row' }, inputEl, extra, nullChk), hintEl));
      fields[k] = f;
      return f;
    }
    function hintFor(a, v) {
      if (typeof v === 'number' && isEpochMs(a.key, v)) return '= ' + fmtTime(v) + ' (Myanmar time)';
      if (a.type === 'datetime' && v) return '= ' + fmtTime(v) + ' (Myanmar time)';
      if (a.type === 'string' && a.size && typeof v === 'string' && v.length > a.size * 0.8) return `${fmtNum(v.length)} / ${fmtNum(a.size)} characters`;
      return '';
    }

    const form = h('div', {}, schema.attributes.map((a) => control(a)));
    const jsonArea = h('textarea', { class: 'input', rows: 28 });
    const meta = doc ? h('div', { class: 'panel pad', style: 'margin-bottom:14px' }, h('div', { class: 'kv' },
      h('div', {}, 'Document ID'), h('div', {}, h('span', { class: 'idv' }, doc.$id), ' ', h('button', { class: 'btn small ghost', onclick: () => copy(doc.$id) }, 'Copy')),
      h('div', {}, 'Created'), h('div', {}, fmtTime(doc.$createdAt)),
      h('div', {}, 'Updated'), h('div', {}, fmtTime(doc.$updatedAt)))) : h('div', { class: 'field' }, h('label', {}, 'Document ID', h('small', {}, 'optional')), h('div', { class: 'ctl' }, idInput));

    const tabsEl = h('div', { class: 'tabs' });
    const drawTabs = () => {
      tabsEl.replaceChildren(
        h('a', { role: 'button', class: tab === 'form' ? 'active' : '', onclick: () => switchTab('form') }, 'Fields'),
        h('a', { role: 'button', class: tab === 'json' ? 'active' : '', onclick: () => switchTab('json') }, 'JSON'),
        doc ? h('a', { role: 'button', class: tab === 'history' ? 'active' : '', onclick: () => switchTab('history') }, `Console history (${history.length})`) : null);
    };
    const currentData = () => Object.fromEntries(schema.attributes.map((a) => [a.key, values[a.key] ?? null]));
    function switchTab(next) {
      if (tab === 'json' && next !== 'json' && !applyJson()) return;
      tab = next; drawTabs();
      if (tab === 'form') body.replaceChildren(meta, tabsEl, moneyWarn, form);
      if (tab === 'json') { jsonArea.value = JSON.stringify(currentData(), null, 2); body.replaceChildren(meta, tabsEl, h('div', { class: 'hint', style: 'margin-bottom:6px' }, 'Edit as JSON (attributes only; $ fields are system fields).'), jsonArea); }
      if (tab === 'history') body.replaceChildren(meta, tabsEl, history.length ? h('div', { class: 'tablewrap' }, h('table', { class: 'grid' },
        h('tbody', {}, history.map((x) => h('tr', { class: 'static' }, h('td', {}, fmtTime(x.at)), h('td', {}, h('span', { class: 'pill' }, x.action)), h('td', { class: 'muted' }, x.ip))))))
        : h('div', { class: 'muted' }, 'Never changed from the console.'));
    }
    function applyJson() {
      let x;
      try { x = JSON.parse(jsonArea.value); if (!x || typeof x !== 'object' || Array.isArray(x)) throw new Error('must be an object'); }
      catch (e) { toast('JSON: ' + e.message, 'err'); return false; }
      for (const [k, v] of Object.entries(x)) if (!k.startsWith('$')) {
        if (!schema.attributes.some((a) => a.key === k)) { toast(`Unknown attribute "${k}"`, 'err'); return false; }
        mark(k, v);
      }
      // rebuild the form with the new values
      const snapshot = { ...values };
      form.replaceChildren(...schema.attributes.map((a) => control(a, snapshot[a.key] ?? null)));
      for (const k of Object.keys(snapshot)) mark(k, snapshot[k]);
      return true;
    }

    async function save() {
      if (tab === 'json' && !applyJson()) return;
      saveBtn.disabled = true;
      try {
        if (doc) {
          if (!changed.size) { toast('Nothing changed'); return; }
          const data = Object.fromEntries([...changed].map((k) => [k, values[k]]));
          const updated = await api(`/collections/${encodeURIComponent(c)}/documents/${encodeURIComponent(doc.$id)}`, { method: 'PATCH', body: { data, expect: Object.fromEntries(Object.keys(data).map((k) => [k, doc[k] ?? null])) } });
          toast('Saved', 'ok'); close(); onChange && onChange();
          return updated;
        }
        const data = Object.fromEntries(Object.entries(currentData()).filter(([, v]) => v !== null && v !== ''));
        // New app account: the app signs in with sha256(passcode), so store it that way.
        if ((c === 'UserAccount' || c === 'Customer') && /^\d{4,12}$/.test(String(data.passcode || '').trim())) data.passcode = await sha256(String(data.passcode).trim());
        const created = await api(`/collections/${encodeURIComponent(c)}/documents`, { method: 'POST', body: { documentId: idInput.value.trim(), data } });
        toast('Created ' + created.$id, 'ok'); close(); bumpCount(c, 1); onChange && onChange();
      } catch (e) { toast(e.message, 'err'); } finally { saveBtn.disabled = false; }
    }
    async function del() {
      const confirmIn = h('input', { class: 'input mono', placeholder: doc.$id });
      const ok = await modal({ title: 'Delete document?', text: 'Type the document ID to confirm. This cannot be undone.', body: confirmIn, okText: 'Delete', danger: true,
        onOk: async () => { if (confirmIn.value.trim() !== doc.$id) { toast('ID does not match', 'err'); return false; } return api(`/collections/${encodeURIComponent(c)}/documents/${encodeURIComponent(doc.$id)}`, { method: 'DELETE' }); } });
      if (ok) { toast('Deleted', 'ok'); close(); bumpCount(c, -1); onChange && onChange(); }
    }

    drawTabs();
    body.replaceChildren(meta, tabsEl, moneyWarn, form);
    const wrap = h('div', { class: 'overlay', onclick: (e) => { if (e.target === wrap) { if (!changed.size || confirm('Discard unsaved changes?')) close(); } } },
      h('div', { class: 'drawer' },
        h('header', {}, h('div', { class: 't' }, h('div', { class: 'muted', style: 'font-size:12px' }, c), h('b', {}, doc ? (doc.name || doc.phone || doc.$id) : 'New document')),
          h('button', { class: 'btn ghost', onclick: close, title: 'Close (Esc)' }, '✕')),
        body,
        h('footer', {}, doc ? h('button', { class: 'btn danger', onclick: del }, 'Delete') : null, status, h('button', { class: 'btn', onclick: close }, 'Cancel'), saveBtn)));
    document.body.append(wrap);
  }
  const bumpCount = (c, d) => { const x = state.overview?.collections.find((y) => y.id === c); if (x) x.rows = Math.max(0, x.rows + d); };

  async function setPasscode(c, doc, done) {
    const p1 = h('input', { class: 'input mono', inputmode: 'numeric', placeholder: 'New passcode (digits)', autocomplete: 'new-password' });
    const p2 = h('input', { class: 'input mono', inputmode: 'numeric', placeholder: 'Repeat', autocomplete: 'new-password', style: 'margin-top:8px' });
    const ok = await modal({ title: 'Set new passcode', text: `${doc.name || ''} ${doc.phone || ''} — the person signs in with this passcode from now on.`, body: h('div', {}, p1, p2), okText: 'Set passcode',
      onOk: async () => {
        if (p1.value !== p2.value) { toast('The two passcodes differ', 'err'); return false; }
        return api(`/collections/${encodeURIComponent(c)}/documents/${encodeURIComponent(doc.$id)}/passcode`, { method: 'POST', body: { passcode: p1.value } });
      } });
    if (ok) { toast('Passcode changed', 'ok'); done(); }
  }

  // ------------------------------------------------------------------ storage
  async function renderStorage(b) {
    let offset = 0, search = '';
    const grid = h('div'), pager = h('div', { class: 'pager' });
    const url = (f, kind = 'view') => `/v1/storage/buckets/${encodeURIComponent(b)}/files/${encodeURIComponent(f.id)}/${kind}`;
    async function load() {
      grid.replaceChildren(h('div', { class: 'empty' }, 'Loading…'));
      const r = await api(`/storage/${encodeURIComponent(b)}?limit=48&offset=${offset}&search=${encodeURIComponent(search)}`);
      grid.replaceChildren(r.files.length ? h('div', { class: 'files' }, r.files.map((f) => {
        const isImg = /^image\//.test(f.mime), isAudio = /^audio\//.test(f.mime), isVideo = /^video\//.test(f.mime);
        return h('div', { class: 'file' },
          h('a', { class: 'thumb', href: url(f), target: '_blank', rel: 'noopener' }, isImg ? h('img', { src: url(f), loading: 'lazy', alt: f.name }) : isAudio ? '♪' : isVideo ? '▶' : '▤'),
          isAudio ? h('audio', { controls: true, preload: 'none', src: url(f) }) : null,
          h('div', { class: 'meta' }, h('b', { title: f.name }, f.name), h('span', {}, `${f.mime} · ${fmtBytes(f.size)}`), h('span', {}, f.createdAt ? fmtTime(f.createdAt) : ''), h('span', { class: 'idv', title: f.id }, f.id)),
          h('div', { class: 'acts' }, h('button', { class: 'btn small', onclick: () => copy(location.origin + url(f)) }, 'Copy URL'),
            h('a', { class: 'btn small', href: url(f, 'download') }, '⇩'),
            h('button', { class: 'btn small danger', onclick: async () => {
              const okd = await modal({ title: 'Delete file?', text: `${f.name} — anything still pointing at this file will show nothing.`, okText: 'Delete', danger: true,
                onOk: () => api(`/storage/${encodeURIComponent(b)}/${encodeURIComponent(f.id)}`, { method: 'DELETE' }) });
              if (okd) { toast('File deleted', 'ok'); load(); }
            } }, '🗑')));
      })) : h('div', { class: 'panel empty' }, 'No files'));
      pager.replaceChildren(h('span', {}, `${fmtNum(r.total ? offset + 1 : 0)}–${fmtNum(offset + r.files.length)} of ${fmtNum(r.total)}`),
        h('button', { class: 'btn small', disabled: offset === 0, onclick: () => { offset = Math.max(0, offset - 48); load(); } }, '‹ Prev'),
        h('button', { class: 'btn small', disabled: offset + r.files.length >= r.total, onclick: () => { offset += 48; load(); } }, 'Next ›'));
    }
    const s = h('input', { class: 'input', placeholder: 'Search file ID, name or type…' });
    let t; s.addEventListener('input', () => { clearTimeout(t); t = setTimeout(() => { search = s.value.trim(); offset = 0; load(); }, 350); });
    shell('s:' + b, [h('div', { class: 'crumbs' }, 'Storage'), h('h1', {}, b), h('div', { class: 'toolbar' }, h('div', { class: 'search' }, s)), grid, pager]);
    load();
  }

  // ------------------------------------------------------------------ activity
  async function activityTable(filter = {}) {
    const box = h('div');
    let before = null;
    const rowsEl = h('tbody');
    const more = h('button', { class: 'btn small', onclick: () => page() }, 'Load older');
    async function page() {
      const p = new URLSearchParams(filter); if (before) p.set('before', before);
      const r = await api('/audit?' + p);
      for (const x of r.entries) {
        const detail = x.action === 'update' ? Object.keys(x.after || {}).map((k) => `${k}: ${short(x.before?.[k])} → ${short(x.after[k])}`).join('  ·  ')
          : x.action === 'sql' ? x.after?.query : x.action === 'export' ? `${x.after?.rows} rows` : x.action === 'passcode' ? 'new passcode set' : '';
        rowsEl.append(h('tr', { class: x.collection && x.doc_id && !x.action.startsWith('file') ? '' : 'static', onclick: () => { if (x.collection && x.doc_id && ['create', 'update', 'passcode'].includes(x.action)) openDoc(x.collection, x.doc_id, () => {}).catch((e) => toast(e.message, 'err')); } },
          h('td', {}, fmtTime(x.at)), h('td', {}, h('span', { class: 'pill' + (x.action.includes('failed') || x.action.includes('delete') ? ' accent' : '') }, x.action)),
          h('td', {}, x.collection), h('td', { class: 'idv' }, x.doc_id), h('td', { title: detail || '', style: 'max-width:520px' }, detail || ''), h('td', { class: 'muted' }, x.ip)));
      }
      before = r.entries.at(-1)?.id || before;
      more.style.display = r.entries.length < 100 ? 'none' : '';
      if (!rowsEl.children.length) box.replaceChildren(h('div', { class: 'panel empty' }, 'Nothing yet'));
    }
    box.append(h('div', { class: 'tablewrap' }, h('table', { class: 'grid' }, h('thead', {}, h('tr', {}, ['Time (MMT)', 'Action', 'Collection', 'Document', 'Details', 'IP'].map((x) => h('th', {}, x)))), rowsEl)), h('div', { class: 'pager' }, more));
    await page();
    return box;
  }
  const short = (v) => { const s = v === undefined ? '∅' : JSON.stringify(v); return s.length > 60 ? s.slice(0, 60) + '…' : s; };
  async function renderActivity() {
    shell('activity', [h('h1', {}, 'Activity log'), h('p', { class: 'muted', style: 'margin-top:-10px' }, 'Every sign-in, change, export and SQL query made from this console.'), await activityTable()]);
  }

  // ------------------------------------------------------------------ SQL
  const PRESETS = [
    { name: 'SuperAdmin / Admin accounts', sql: `SELECT "$id", name, phone, "userId", role, balance, "bannedUntil", "$updatedAt"\nFROM app."UserAccount"\nWHERE role IN ('SuperAdmin', 'Admin', 'Monitor')\nORDER BY role, name` },
    { name: 'Today\'s orders by status', sql: `SELECT status, count(*)\nFROM app."RideOrder"\nWHERE "$createdAt" >= date_trunc('day', now() AT TIME ZONE 'Asia/Yangon') AT TIME ZONE 'Asia/Yangon'\nGROUP BY status ORDER BY 2 DESC` },
    { name: 'Drivers online now', sql: `SELECT count(*) AS drivers_online\nFROM app."ActiveDriverLocation"\nWHERE "$updatedAt" > now() - interval '2 minutes'` },
    { name: 'Largest tables', sql: `SELECT relname AS "table", n_live_tup AS rows, pg_size_pretty(pg_total_relation_size(relid)) AS size\nFROM pg_stat_user_tables ORDER BY pg_total_relation_size(relid) DESC LIMIT 20` },
    { name: 'Slowest queries', sql: `SELECT round(mean_exec_time::numeric, 1) AS avg_ms, calls, left(query, 120) AS query\nFROM pg_stat_statements ORDER BY mean_exec_time DESC LIMIT 20` },
  ];
  function renderSql() {
    const ta = h('textarea', { class: 'input', spellcheck: 'false', value: store.get('sqlDraft', PRESETS[0].sql) });
    const out = h('div');
    const run = async () => {
      store.set('sqlDraft', ta.value);
      out.replaceChildren(h('div', { class: 'muted' }, 'Running…'));
      try {
        const r = await api('/sql', { method: 'POST', body: { query: ta.value } });
        out.replaceChildren(h('div', { class: 'muted', style: 'margin-bottom:8px' }, `${r.command || ''} · ${fmtNum(r.rowCount)} row${r.rowCount === 1 ? '' : 's'} · ${r.ms} ms${r.truncated ? ' · showing first 1,000' : ''}`),
          r.columns.length ? h('div', { class: 'tablewrap' }, h('table', { class: 'grid' }, h('thead', {}, h('tr', {}, r.columns.map((x) => h('th', {}, x)))),
            h('tbody', {}, r.rows.map((row) => h('tr', { class: 'static' }, row.map((v) => v === null ? h('td', {}, h('span', { class: 'nullv' }, 'NULL')) : h('td', { title: typeof v === 'object' ? JSON.stringify(v) : String(v) }, typeof v === 'object' ? JSON.stringify(v) : String(v)))))))) : null);
      } catch (e) { out.replaceChildren(h('div', { class: 'dangerbox mono' }, e.message)); }
    };
    ta.addEventListener('keydown', (e) => { if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') { e.preventDefault(); run(); } });
    shell('sql', [h('h1', {}, 'SQL query'),
      h('p', { class: 'muted', style: 'margin-top:-10px' }, 'Read-only: one SELECT / EXPLAIN / SHOW at a time (8 s limit). App collections live in schema app, e.g. app."UserAccount". To change data use the collections (validated, realtime, logged).'),
      h('div', { class: 'sqlbox' }, h('div', { class: 'presets' }, PRESETS.map((p) => h('button', { class: 'btn small', onclick: () => { ta.value = p.sql; run(); } }, p.name))), ta,
        h('div', { class: 'toolbar' }, h('button', { class: 'btn primary', onclick: run }, '▶ Run'), h('span', { class: 'muted' }, 'Ctrl + Enter'))), out]);
    ta.focus();
  }

  boot();
})();
