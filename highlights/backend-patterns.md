# Backend & Operations Patterns (Sanitized Excerpts)

Representative patterns from `callme-core` (Node.js 22 + PostgreSQL 16) and the deployment tooling.

---

## 1. Bounded `SKIP LOCKED` Session Pruning (Zero Forced Sign-Outs)

Unbounded session rows degrade authentication lookups and can eventually hit per-account verification ceilings during phone switches. Rather than running a massive locking `DELETE`, a 15-minute worker job drains expired, revoked, and redundant same-device sessions in small non-blocking batches while preserving the newest 5 sessions per device plus a 10-minute grace window:

```sql
WITH ranked AS (
  SELECT id,
         ROW_NUMBER() OVER (
           PARTITION BY user_id, device_id
           ORDER BY created_at DESC
         ) AS rn
  FROM auth_sessions
  WHERE revoked_at IS NULL
    AND expires_at > NOW()
),
candidates AS (
  SELECT s.id
  FROM auth_sessions s
  LEFT JOIN ranked r ON r.id = s.id
  WHERE (
    s.revoked_at IS NOT NULL
    OR s.expires_at <= NOW()
    OR (r.rn > 5 AND s.created_at < NOW() - INTERVAL '10 minutes')
  )
  LIMIT $1
  FOR UPDATE OF s SKIP LOCKED
)
DELETE FROM auth_sessions
WHERE id IN (SELECT id FROM candidates);
```

In production, this pattern reduced live session tables from 50k–57k rows down to ~2.1k–2.4k active rows with zero sign-outs.

---

## 2. Serialisable Transaction Runner With Per-Client Query Serialization

Accepting an order, auto-freezing an expired order, and settling a wallet run under `ISOLATION LEVEL SERIALIZABLE`. Two subtle hazards appear under concurrency in Node.js `pg`:
1. Concurrent `Promise.all` queries sharing one checked-out `pg.Client` can interleave statements on the wire.
2. Serialization conflicts (`40001`) and deadlocks (`40P01`) must retry the entire unit of work cleanly.

```js
async function runSerializable(pool, fn, { maxAttempts = 4 } = {}) {
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const client = await pool.connect();
    let chain = Promise.resolve();
    const serializedQuery = (...args) => {
      const next = chain.then(() => client.query(...args));
      chain = next.catch(() => {});
      return next;
    };

    try {
      await serializedQuery('BEGIN ISOLATION LEVEL SERIALIZABLE');
      const result = await fn({ query: serializedQuery });
      await serializedQuery('COMMIT');
      return result;
    } catch (err) {
      await serializedQuery('ROLLBACK').catch(() => {});
      const retryable = err?.code === '40001' || err?.code === '40P01';
      if (!retryable || attempt === maxAttempts) throw err;
      await new Promise((r) => setTimeout(r, 25 * attempt + Math.floor(Math.random() * 25)));
    } finally {
      client.release();
    }
  }
}
```

---

## 3. Staged Zero-Leftover Rollback Deploy Contract

Deploying directly into the live application directory means a readiness-gate failure rolls back the container image while leaving newer source files on disk. Building from an isolated staging directory avoids split-brain state completely:

```
1. pg_dump pre-deploy backup -> verified non-empty archive
2. Upload release tarball -> isolated $STAGE directory (never touching $APP_DIR)
3. Build container image from $STAGE and bring up candidate stack
4. Run readiness gate (API health + DB migration status + smoke probes)
   ├── PASS -> rsync $STAGE -> $APP_DIR (excluding secrets/, .*.env*, docker-compose.yml, deploy/)
   └── FAIL -> restore previous Docker image tag, discard $STAGE ($APP_DIR untouched)
```

This deploy contract is covered by an automated 10-scenario verification suite testing both clean promotions and mid-deploy rollback preservation of secrets, `.env` files, and live directory state.
