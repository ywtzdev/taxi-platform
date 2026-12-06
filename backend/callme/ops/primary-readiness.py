import subprocess,json,ssl,socket,time,urllib.request,shutil,sys
CONFIG={'host': 'callme.kaitykoko.net', 'paths': ['/healthz'], 'containers': ['callme-core-db-1', 'callme-core-api-1', 'callme-core-worker-1', 'callme-core-realtime-1', 'callme-core-caddy-1', 'callme-core-geo-relay-1'], 'apis': ['callme-core-api-1']}
NODE='\nimport {pool} from \'./src/db.js\';\nconst c=await pool.connect();let ok=true;const r={};\ntry {\n await c.query(\'BEGIN READ ONLY\');\n r.jobs=(await c.query("SELECT count(*) FILTER(WHERE dead_at IS NOT NULL) AS dead,count(*) FILTER(WHERE dead_at IS NULL AND run_at<now()-interval \'10 minutes\') AS overdue,count(*) FILTER(WHERE locked_at<now()-interval \'2 minutes\') AS abandoned FROM jobs")).rows[0];\n r.heartbeat=(await c.query(\'SELECT extract(epoch FROM now()-max(updated_at)) AS age_seconds FROM worker_heartbeat\')).rows[0];\n ok=Object.values(r.jobs).every(v=>Number(v)===0)&&r.heartbeat.age_seconds!==null&&Number(r.heartbeat.age_seconds)<45;\n if((await c.query("SELECT to_regclass(\'federation_outbox\') AS t")).rows[0].t){\n  r.federation=(await c.query("SELECT count(*) AS overdue FROM federation_outbox WHERE delivered_at IS NULL AND run_at<now()-interval \'10 minutes\'")).rows[0];ok=ok&&Number(r.federation.overdue)===0;\n }\n await c.query(\'ROLLBACK\');\n}finally{c.release();await pool.end();}\nconsole.log(JSON.stringify({ok,...r}));process.exitCode=ok?0:1;\n'
out={'ok':True,'containers':{},'databases':{},'https':{}}
for name in CONFIG['containers']:
 p=subprocess.run(['docker','inspect',name],capture_output=True,text=True,timeout=5)
 if p.returncode:healthy=False
 else:
  v=json.loads(p.stdout)[0];healthy=v['State']['Running'] and not v['State']['OOMKilled'] and v['State'].get('Health',{}).get('Status','healthy')=='healthy'
 out['containers'][name]=healthy;out['ok']=out['ok'] and healthy
for name in CONFIG['apis']:
 try:
  p=subprocess.run(['docker','exec','-i','-w','/app',name,'node','--input-type=module','-e',NODE],capture_output=True,text=True,timeout=12)
  value=json.loads(p.stdout.strip().splitlines()[-1]);healthy=p.returncode==0 and value['ok'];out['databases'][name]=value
 except Exception:healthy=False;out['databases'][name]={'ok':False}
 out['ok']=out['ok'] and healthy
for path in CONFIG['paths']:
 try:
  # Cloudflare refuses the default Python-urllib user agent (403).
  with urllib.request.urlopen(urllib.request.Request('https://'+CONFIG['host']+path,headers={'User-Agent':'taxi-readiness/1'}),timeout=6) as response:healthy=response.status==200 and json.load(response).get('ok') is True
 except Exception:healthy=False
 out['https'][path]=healthy;out['ok']=out['ok'] and healthy
try:
 # The origin's own certificate (Cloudflare shows its edge certificate on the public name).
 with socket.create_connection(('127.0.0.1',443),timeout=6) as raw:
  with ssl.create_default_context().wrap_socket(raw,server_hostname=CONFIG['host']) as tls:
   expires=ssl.cert_time_to_seconds(tls.getpeercert()['notAfter']);out['certificateValidBeyond30Days']=expires-time.time()>2592000
except Exception:out['certificateValidBeyond30Days']=False
disk=shutil.disk_usage('/');out['diskFreeAtLeast10Percent']=disk.free/disk.total>=.1
out['ok']=out['ok'] and out['certificateValidBeyond30Days'] and out['diskFreeAtLeast10Percent']
print(json.dumps(out));sys.exit(0 if out['ok'] else 1)
