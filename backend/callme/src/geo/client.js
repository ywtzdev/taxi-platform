const fail=(code,message)=>{throw Object.assign(new Error(message),{status:503,publicCode:code});};
export const geoEnabled=()=>process.env.SELF_HOSTED_GEO_ENABLED==='true';
export function geoConfig(){
 if(!geoEnabled())fail('GEO_NOT_CONFIGURED','Self-hosted maps are not enabled');
 const db=new URL(process.env.DATABASE_URL).pathname.slice(1),tenant=process.env.FEDERATION_TENANT;
 if(!((tenant==='callme'&&db==='callme')||(tenant==='mingalarpar'&&db==='mingalarpar')||process.env.GEO_LOCAL_TEST==='true'&&db.endsWith('_test')))fail('GEO_NOT_CONFIGURED','Geo requires this company primary database');
 const base=process.env.GEO_UPSTREAM_BASE;
 if(!['http://edge:8093','http://geo-relay:8093'].includes(base)&&!(process.env.GEO_LOCAL_TEST==='true'&&/^http:\/\/127\.0\.0\.1:\d{2,5}$/.test(base||'')))fail('GEO_NOT_CONFIGURED','Geo relay is not allowlisted');
 const token=process.env.GEO_BACKEND_TOKEN;if(!/^[a-f0-9]{64}$/.test(token||''))fail('GEO_NOT_CONFIGURED','Geo authentication is missing');
 return {base,token,tenant};
}
export async function geoFetch(path,{body,signal,fetcher=fetch}={}){
 const c=geoConfig();
 try{return await fetcher(c.base+path,{method:body?'POST':'GET',redirect:'error',signal:signal||AbortSignal.timeout(4500),headers:{'x-taxi-app':c.tenant,Authorization:'Bearer '+c.token,...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined});}
 catch{fail('GEO_UNAVAILABLE','The self-hosted map service is temporarily unavailable');}
}
export async function registerGeo(app){
 if(!geoEnabled())return;geoConfig();
 const allowed=/^\/v1\/(?:style\.json|config|search|reverse|typeface\/[a-f0-9]{64}\.ttf|tiles\/[a-f0-9]{64}\/\d{1,2}\/\d{1,8}\/\d{1,8}\.pbf|font\/[A-Za-z0-9%, -]+\/\d{1,5}-\d{1,5}\.pbf)$/;
 app.get('/v1/geo/*',async(req,reply)=>{
  try{
   const url=new URL(req.url,'https://local.invalid'),p=url.pathname.slice('/v1/geo'.length);
   if(!allowed.test(p)||url.search.length>1500)return reply.code(404).send({ok:false});
   if(p==='/v1/style.json'||p==='/v1/config')url.search='?app='+geoConfig().tenant;
   const r=await geoFetch(p+url.search);reply.code(r.status);
   for(const h of ['content-type','cache-control','etag'])if(r.headers.has(h))reply.header(h,r.headers.get(h));
   // fetch decompresses gzip: do not forward compressed encoding/length.
   if(r.status===204)return reply.send();return reply.send(r.body);
  }catch{return reply.code(503).send({ok:false,code:'GEO_UNAVAILABLE',message:'Self-hosted maps are temporarily unavailable'});}
 });
}
