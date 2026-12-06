#!/usr/bin/env bash
set -euo pipefail
cd /opt/mingalar-backend
docker compose exec -T db createdb -U mingalarpar -T template0 mingalarpar_load_test
cleanup(){ docker rm -f mingalarpar-load-api mingalarpar-load-rt >/dev/null 2>&1 || true; }
trap cleanup EXIT
docker compose run --rm -T --no-deps -e PUSH_DELIVERY_ENABLED=false -e FEDERATION_ENABLED=false migrate node --input-type=module -e '
process.env.DATABASE_URL=process.env.DATABASE_URL.replace(/\/mingalarpar$/,"/mingalarpar_load_test");
process.argv[2]="seed";await import("./scripts/load-mingalar.js");'
for service in api realtime; do
  name=api;entry=server.js
  if [[ "$service" == realtime ]];then name=rt;entry=realtime-server.js;fi
  port=8080; if [[ "$service" == realtime ]];then port=8081;fi
  docker compose run -d --no-deps -e PUSH_DELIVERY_ENABLED=false -e FEDERATION_ENABLED=false -e PORT="$port" --name "mingalarpar-load-$name" migrate node --input-type=module -e "
process.env.DATABASE_URL=process.env.DATABASE_URL.replace(/\\/mingalarpar$/, '/mingalarpar_load_test');
process.env.PUBLIC_API_ENABLED='true';process.env.PUSH_DELIVERY_ENABLED='false';
await import('./src/$entry');"
done
docker compose run --rm -T --no-deps -e PUSH_DELIVERY_ENABLED=false -e FEDERATION_ENABLED=false -e LOAD_API=http://mingalarpar-load-api:8080 -e LOAD_RT=ws://mingalarpar-load-rt:8081 -e LOAD_SECONDS=90 migrate node --input-type=module -e '
process.env.DATABASE_URL=process.env.DATABASE_URL.replace(/\/mingalarpar$/,"/mingalarpar_load_test");
for(let i=0;i<20;i++){try{if((await fetch(process.env.LOAD_API+"/healthz")).ok)break;}catch{}await new Promise(r=>setTimeout(r,1000));}
process.argv[2]="drive";await import("./scripts/load-mingalar.js");'
# Retain only the isolated DB for reproducible evidence. Never erase primary data.
