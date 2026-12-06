// Schema only. Never connects to Appwrite or imports production/customer rows.
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';
import { pool } from '../src/db.js';
import { ddlFor } from './import-appwrite.js';

export async function bootstrap() {
  const client = await pool.connect();
  try {
    await client.query('BEGIN');
    await client.query("SELECT pg_advisory_xact_lock(hashtext('mingalarpar-bootstrap'))");
    const exists = await client.query("SELECT to_regclass('app._schema') AS t");
    if (exists.rows[0].t) { await client.query('ROLLBACK'); return; }
    await client.query('CREATE SCHEMA IF NOT EXISTS app');
    await client.query('CREATE TABLE app._schema (collection text PRIMARY KEY, schema jsonb NOT NULL)');
    await client.query(`CREATE TABLE app._files (bucket text NOT NULL, id text NOT NULL, name text NOT NULL,
      mime text NOT NULL, size bigint NOT NULL, sha256 text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
      PRIMARY KEY (bucket,id))`);
    const root = new URL('../schema/', import.meta.url);
    for (const file of fs.readdirSync(root).filter(f => f.endsWith('.json')).sort()) {
      const schema = JSON.parse(fs.readFileSync(new URL(file, root), 'utf8'));
      schema.id = schema.$id || file.slice(0, -5);
      for (const statement of ddlFor(schema)) await client.query(statement);
      await client.query('INSERT INTO app._schema VALUES ($1,$2)', [schema.id, schema]);
    }
    await client.query('COMMIT');
    console.log('Mingalarpar schema created; no business data imported.');
  } catch (e) { await client.query('ROLLBACK'); throw e; }
  finally { client.release(); }
}
if (process.argv[1] === fileURLToPath(import.meta.url)) bootstrap().then(() => pool.end()).catch(e => { console.error(e.message); process.exit(1); });
