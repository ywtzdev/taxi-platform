# Call Me Taxi Backend — Architecture (Node.js + PostgreSQL/PostGIS)

## ဘာကြောင့် ဒီ design လဲ
| ပြဿနာ (Appwrite) | ဖြေရှင်းချက် |
|---|---|
| Dispatch တစ်ဆင့်ချင်း UserAccount အကုန်ဖတ် | PostGIS index query တစ်ကြောင်း (`ST_DWithin` + `<->`) |
| Function execution တိုင်း container/cold start → CPU 100% | Node process ၂ ခု (api, worker) အမြဲ run |
| Accept race ကို DispatchClaim trick နဲ့ ကာ | `SELECT … FOR UPDATE` + unique index (driver တစ်ယောက် live order တစ်ခုပဲ) |
| Client က DB ကို တိုက်ရိုက် read/write | Client က API ကိုပဲ မြင်၊ DB ကို မမြင် |
| Driver GPS တစ်ခုချင်း write | Memory ထဲစု၊ ၁ စက္ကန့် ၁ ခါ batch write |
| Live map ကို user တိုင်း poll | ၂ စက္ကန့် ၁ ခါ query တစ်ခု → WebSocket နဲ့ ဖြန့် |
| Report row အကုန် ဆွဲဖတ် | SQL `GROUP BY` aggregate |

## Components
```
Android ──HTTPS──► Caddy ──► api (Fastify: /v1/action, /v1/ws)
                              │  LISTEN/NOTIFY
                   worker ────┤  (dispatch D1-D4/GLOBAL, timeouts, cleanup)
                              ▼
                   PostgreSQL 16 + PostGIS  ──► nightly pg_dump ──► R2/B2 (off-site)
FCM (Firebase) ◄── api/worker (best-effort push; DB က truth)
```

## Load test ရလဒ် (CPU 4 core, generator ပါ core တူမှာ run)
| | Target (500 live, order 100 ပြိုင်) | 5× (2,500 live, order 500 ပြိုင်) |
|---|---|---|
| Machine CPU ပျမ်းမျှ / အမြင့်ဆုံး | 6% / 9% | 19% / 39% |
| Action p95 | ≤ 19 ms | ≤ 26 ms |
| Offer ရောက်ချိန် p50 | 10 ms | 15 ms |
| Error / double booking / ငွေမကိုက် | 0 / 0 / 0 | 0 / 0 / 0 |
| RAM (api / worker / postgres) | — | 145 MB / 72 MB / ~475 MB |

## Deploy
```bash
sudo bash deploy/setup-vps.sh api.yourdomain.com
```
Backup: ညတိုင်း 03:17 (Yangon)။ လစဉ် `bash deploy/restore-test.sh` run ပါ။
