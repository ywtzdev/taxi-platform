import {pool} from '../src/db.js';
try {
  const result=await pool.query("SELECT 1 FROM worker_heartbeat WHERE updated_at>now()-interval '45 seconds' LIMIT 1");
  process.exitCode=result.rowCount?0:1;
} catch {process.exitCode=1;}
finally {await pool.end();}
