// Server-side latency per action (what the server really spends, independent of any client).
import { monitorEventLoopDelay } from 'node:perf_hooks';

const RING = 5000;
const series = new Map();
const loop = monitorEventLoopDelay({ resolution: 10 });
loop.enable();

export function record(name, ms, ok = true) {
  let s = series.get(name);
  if (!s) { s = { values: new Float64Array(RING), n: 0, errors: 0 }; series.set(name, s); }
  s.values[s.n % RING] = ms;
  s.n++;
  if (!ok) s.errors++;
}

const pct = (sorted, p) => (sorted.length ? sorted[Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))] : 0);
export function snapshot() {
  const out = {};
  for (const [name, s] of series) {
    const v = Array.from(s.values.subarray(0, Math.min(s.n, RING))).sort((a, b) => a - b);
    out[name] = { count: s.n, errors: s.errors, p50: +pct(v, 50).toFixed(1), p95: +pct(v, 95).toFixed(1), p99: +pct(v, 99).toFixed(1), max: +(v.at(-1) || 0).toFixed(1) };
  }
  return { actions: out, eventLoopLagMs: { p50: +(loop.percentile(50) / 1e6).toFixed(1), p99: +(loop.percentile(99) / 1e6).toFixed(1), max: +(loop.max / 1e6).toFixed(1) } };
}
export function reset() { series.clear(); loop.reset(); }

// ---- diagnostics (internal only; Caddy never forwards /internal/*)
import inspector from 'node:inspector/promises';
let lastCpu = process.cpuUsage(), lastAt = performance.now();
export function processStats(pool) {
  const now = performance.now(), cpu = process.cpuUsage(lastCpu), wall = (now - lastAt) * 1000;
  lastCpu = process.cpuUsage(); lastAt = now;
  const m = process.memoryUsage();
  return { cpuPercentSinceLast: +((100 * (cpu.user + cpu.system)) / Math.max(1, wall)).toFixed(1), rssMiB: Math.round(m.rss / 1048576), heapMiB: Math.round(m.heapUsed / 1048576),
    pool: pool ? { total: pool.totalCount, idle: pool.idleCount, waiting: pool.waitingCount } : null };
}
/** CPU profile of this process for `seconds`; returns the functions with the most self time. */
export async function cpuProfile(seconds = 20) {
  const s = new inspector.Session(); s.connect();
  try {
    await s.post('Profiler.enable'); await s.post('Profiler.setSamplingInterval', { interval: 1000 });
    await s.post('Profiler.start');
    await new Promise((r) => setTimeout(r, Math.min(60, Math.max(1, seconds)) * 1000));
    const { profile } = await s.post('Profiler.stop');
    const dt = profile.timeDeltas, self = new Map(), byId = new Map(profile.nodes.map((n) => [n.id, n]));
    const total = dt.reduce((a, b) => a + b, 0) || 1;
    profile.samples.forEach((id, i) => {
      const f = byId.get(id).callFrame;
      const key = `${f.functionName || '(anonymous)'} ${String(f.url).replace(/^.*\/app\//, '').replace(/^file:\/\//, '')}:${f.lineNumber + 1}`;
      self.set(key, (self.get(key) || 0) + (dt[i] || 0));
    });
    return [...self.entries()].sort((a, b) => b[1] - a[1]).slice(0, 30).map(([k, us]) => `${(100 * us / total).toFixed(1).padStart(5)}%  ${k}`);
  } finally { s.disconnect(); }
}
