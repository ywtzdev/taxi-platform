// Server-side timing report (time spent inside the server), for a load test driven from another machine.
//   docker exec callme-core-api-1 node scripts/metrics-report.js            print
//   docker exec callme-core-api-1 node scripts/metrics-report.js --reset    reset both processes
const API = process.env.API_URL || 'http://127.0.0.1:8080', RT = process.env.RT_URL || 'http://realtime:8081';
const pi = process.argv.indexOf('--profile');
if (pi > 0) { // --profile api|realtime : 30 s CPU profile, top functions
  const u = process.argv[pi + 1] === 'realtime' ? RT : API;
  const j = await (await fetch(u + '/internal/profile?seconds=30')).json();
  console.log(j.top.slice(0, 12).map((l) => '  ' + l).join('\n')); process.exit(0);
}
if (process.argv.includes('--check')) {
  // Monitoring: one JSON line about the window since the last check, then start a new window.
  const out = { slow: [], apiLagP99: 0, rtLagP99: 0, requests: 0 };
  for (const [name, u] of [['api', API], ['rt', RT]]) {
    try {
      const m = await (await fetch(u + '/internal/metrics')).json();
      out[name + 'LagP99'] = m.eventLoopLagMs.p99;
      for (const [k, v] of Object.entries(m.actions || {})) {
        out.requests += v.count;
        if (v.count >= 30 && v.p95 > 200 && !k.includes('ISSUE_SESSION')) out.slow.push(`${k.replace('v39-business-ops:', '')} p95 ${Math.round(v.p95)} ms (${v.count})`);
      }
      await fetch(u + '/internal/metrics/reset', { method: 'POST' });
    } catch (e) { out[name + 'Error'] = e.message; }
  }
  console.log(JSON.stringify(out)); process.exit(0);
}
if (process.argv.includes('--reset')) {
  for (const u of [API, RT]) await fetch(u + '/internal/metrics/reset', { method: 'POST' }).catch(() => {});
  console.log('server metrics reset'); process.exit(0);
}
const m = await (await fetch(API + '/internal/metrics')).json();
const r = await (await fetch(RT + '/internal/metrics')).json().catch(() => null);
console.log('SERVER SIDE (time inside the api process)');
console.log('  ' + 'operation'.padEnd(52) + 'count'.padStart(7) + '    p50    p95    p99    max');
for (const [k, v] of Object.entries(m.actions).sort()) {
  console.log('  ' + k.slice(0, 52).padEnd(52) + String(v.count).padStart(7) + [v.p50, v.p95, v.p99, v.max].map((x) => String(Math.round(x)).padStart(7)).join(''));
}
const ops = Object.entries(m.actions).filter(([k]) => !k.includes('ISSUE_SESSION')).sort((a, b) => b[1].p95 - a[1].p95);
console.log(`  => server p95 <= 200 ms for ${ops.filter(([, v]) => v.p95 <= 200).length}/${ops.length} operations; worst: ${ops.slice(0, 3).map(([k, v]) => `${k.replace('v39-business-ops:', '')} ${Math.round(v.p95)} ms`).join(', ')}`);
console.log(`  api event loop lag: p50 ${m.eventLoopLagMs.p50} ms, p99 ${m.eventLoopLagMs.p99} ms, max ${m.eventLoopLagMs.max} ms | rss ${m.process.rssMiB} MiB | DB pool waiting now ${m.process.pool?.waiting}`);
if (r) console.log(`  realtime event loop lag: p50 ${r.eventLoopLagMs.p50} ms, p99 ${r.eventLoopLagMs.p99} ms, max ${r.eventLoopLagMs.max} ms | rss ${r.process.rssMiB} MiB | sockets now ${r.realtime?.sockets}`);
