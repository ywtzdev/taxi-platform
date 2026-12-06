#!/bin/sh
set -eu
cd /opt/mingalar-backend
docker compose --profile android-staging run --rm --no-deps migrate-staging node --input-type=module -e '
  process.env.DATABASE_URL=process.env.DATABASE_URL.replace(/\/mingalarpar_staging_import_android$/, "/mingalarpar_test");
  if(!process.env.DATABASE_URL.endsWith("/mingalarpar_test"))throw new Error("Test database guard failed");
  process.env.PUBLIC_API_ENABLED="true";
  const {spawnSync}=await import("node:child_process");
  const r=spawnSync(process.execPath,["--test","--test-concurrency=1","test/integration.test.js","test/transport.test.js"],{env:process.env,stdio:"inherit"});
  process.exit(r.status??1);
'
