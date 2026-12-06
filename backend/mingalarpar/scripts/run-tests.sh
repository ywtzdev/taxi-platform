#!/bin/sh
set -eu
cd /opt/mingalar-backend
if ! docker compose exec -T db psql -U mingalarpar -d postgres -Atc "SELECT 1 FROM pg_database WHERE datname='mingalarpar_test'" | grep -qx 1; then
  docker compose exec -T db createdb -U mingalarpar mingalarpar_test
fi
docker compose run --rm --no-deps migrate node --input-type=module -e '
  process.env.DATABASE_URL=process.env.DATABASE_URL.replace(/\/mingalarpar$/, "/mingalarpar_test");
  if(!process.env.DATABASE_URL.endsWith("/mingalarpar_test"))throw new Error("Test database guard failed");
  process.env.PUBLIC_API_ENABLED="true";
  const {spawnSync}=await import("node:child_process");
  const r=spawnSync(process.execPath,["--test","--test-concurrency=1","test/integration.test.js"],{env:process.env,stdio:"inherit"});
  process.exit(r.status??1);
'
