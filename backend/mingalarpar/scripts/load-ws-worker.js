// Load-test helper (worker thread): holds a share of the realtime sockets so that receiving ~13k frames/s
// does not distort the main thread's HTTP timings. Latencies use timestamps carried in the payloads.
import { parentPort, workerData } from 'node:worker_threads';
import WebSocket from 'ws';

const { tokens, wsTarget, channels } = workerData;
let events = 0, errors = 0, stopping = false;
const gps = [], chat = [], connect = [];
const sockets = [];
const ch = (channels || ['RideOrder', 'ChatMessage', 'ActiveDriverLocation'].map((c) => `databases.callmetaxi.collections.${c}.documents`)).map((c) => 'channels[]=' + encodeURIComponent(c)).join('&');
const RE_LU = /"lastUpdated":(\d+)/, RE_CHAT = /load test lt-chat-[0-9a-f]+ (\d+)/;

function open(token, sample) {
  return new Promise((resolve) => {
    const t = performance.now();
    const ws = new WebSocket(`${wsTarget.replace(/^http/, 'ws')}/v1/realtime?project=callme&${ch}`, { headers: { cookie: 'callme_session=' + encodeURIComponent(token) } });
    let ok = false;
    ws.on('message', (m) => {
      if (!ok) { ok = true; connect.push(performance.now() - t); return resolve(ws); }
      events++;
      if (!sample) return;
      const s = m.toString();
      const lu = s.includes('"lt-loc-') && RE_LU.exec(s); if (lu) gps.push(Date.now() - Number(lu[1]));
      const c = s.includes('lt-chat-') && RE_CHAT.exec(s); if (c) chat.push(Date.now() - Number(c[1]));
    });
    ws.on('error', () => { errors++; resolve(null); });
    ws.on('close', () => { if (!stopping) errors++; });
  });
}
for (let i = 0; i < tokens.length; i += 50) {
  sockets.push(...await Promise.all(tokens.slice(i, i + 50).map((t, k) => (t ? open(t, (i + k) % 25 === 0) : null))));
}
parentPort.postMessage({ type: 'ready', open: sockets.filter(Boolean).length, connect });
parentPort.on('message', (m) => {
  if (m === 'stop') { stopping = true; for (const s of sockets) s?.close(); parentPort.postMessage({ type: 'done', events, errors, gps, chat, connect }); }
});
