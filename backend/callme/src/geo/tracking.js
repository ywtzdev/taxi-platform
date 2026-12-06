// Authenticated, self-hosted-only Customer tracking. Never falls back to a hosted provider.
import {geoEnabled,geoConfig} from './client.js';
import {fetchCustomerRoadRoute} from './quote.js';
const terminal=new Set(['completed','complete','cancelled','canceled','expired','frozen','deleted','archived']);
const point=p=>p&&Number.isFinite(p.lat)&&Number.isFinite(p.lng)&&Math.abs(p.lat)<=90&&Math.abs(p.lng)<=180&&!(p.lat===0&&p.lng===0);
export const selfHostedTrackingBody=(id,body)=>id==='callmetaxi-v39-business-ops-v1'&&String(body?.action||'').toUpperCase()==='CUSTOMER_DRIVER_TRACKING'&&body?.routeProvider==='self-hosted-only';
export function coordinateFromLink(value){
 if(typeof value!=='string')return null;
 let s=value;try{s=decodeURIComponent(s)}catch{}
 const m=/[?&](?:q|query|destination)=(-?\d+(?:\.\d+)?),\s*(-?\d+(?:\.\d+)?)(?:&|$)/i.exec(s);
 if(!m)return null;const p={lat:Number(m[1]),lng:Number(m[2])};return point(p)?p:null;
}
export function trackingTarget(order,result){
 const status=String(order.transferStatus||order.status).toLowerCase();
 if(terminal.has(status)||order.iceOrder===true)return null;
 const started=order.distanceOver100m===true||['started','departed'].includes(result.rideStage)||['in_progress','started','driving'].includes(status);
 if(started){const end=coordinateFromLink(order.dropoffMapLink);return end?{target:'destination',point:end}:null;}
 return point(result.pickup)?{target:'pickup',point:result.pickup}:null;
}
function encode(points){let a=0,b=0,out='';const part=v=>{v=v<0?~(v<<1):v<<1;let s='';while(v>=32){s+=String.fromCharCode((32|(v&31))+63);v>>=5;}return s+String.fromCharCode(v+63)};
 for(const p of points){const x=Math.round(p[0]*1e5),y=Math.round(p[1]*1e5);out+=part(x-a)+part(y-b);a=x;b=y;}return out;}
export function createTrackingRoutes({enabled=geoEnabled,tenant=()=>geoConfig().tenant,fetchRoad=fetchCustomerRoadRoute,now=Date.now,ttlMs=12000}={}){
 const entries=new Map(),inflight=new Map();
 return {async route({actor,order,result}){
  if(!enabled())return {available:false,reason:'SELF_HOSTED_ONLY'};
  if(result.driverLocationState!=='fresh'||!point(result.driver))return {available:false,reason:'DRIVER_GPS_UNAVAILABLE'};
  const dest=trackingTarget(order,result);if(!dest)return {available:false,reason:'DESTINATION_UNAVAILABLE'};
  const key=[tenant(),order.$id,actor.userId,dest.target,dest.point.lat,dest.point.lng].join(':');
  const prior=entries.get(key),time=now();
  const moved=prior?Math.hypot((result.driver.lat-prior.start.lat)*111195,(result.driver.lng-prior.start.lng)*106000):Infinity;
  if(prior&&time-prior.at<ttlMs&&moved<50)return {...prior.value,target:dest.target};
  if(inflight.has(key))return inflight.get(key);
  const task=(async()=>{
   try{const value=await fetchRoad(null,actor.userId,order.$id,result.driver,dest.point,encode);
    if(value.provider!=='self-hosted-ors'||value.available!==true)return {available:false,reason:'SELF_HOSTED_ONLY'};
    const out={...value,target:dest.target};entries.set(key,{at:now(),start:{lat:result.driver.lat,lng:result.driver.lng},value:out});
    if(entries.size>512)entries.delete(entries.keys().next().value);return out;
   }catch(error){return {available:false,reason:error?.code==='CUSTOMER_ROUTE_POINT_OFF_ROAD'?'ROUTE_POINT_OFF_ROAD':'CUSTOMER_ROUTE_UNAVAILABLE'};}
   finally{inflight.delete(key);}
  })();inflight.set(key,task);return task;
 }};
}
const routes=createTrackingRoutes();
export async function decorateSelfHostedTracking(id,body,response,{runNative,legacy}={}){
 if(!selfHostedTrackingBody(id,body)||response.status>=400||response.body?.ok!==true)return response;
 const result=response.body.result;if(!result||result.orderId!==String(body.orderId||''))return response;
 // The native handler already authenticated the exact order. Recheck that identity in the read TX.
 const auth=await runNative(async ctx=>{
  const actor=await legacy().actorFromSession(ctx.api,body);const order=await ctx.api.get('RideOrder',String(body.orderId));
  if(order.creatorId!==actor.userId&&order.createdBy!==actor.phone)return null;
  return {actor,order};
 },{isolation:'READ COMMITTED'});
 result.customerDemandFare=auth?Number(auth.order.customerDemandFare)||0:0;
 result.route=null;result.routeTarget=auth?trackingTarget(auth.order,result)?.target||'':'';
 if(!auth||body.includeRoute===false)return response;
 result.route=await routes.route({...auth,result});return response;
}
