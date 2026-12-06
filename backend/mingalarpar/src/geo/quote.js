// Original identity, pricing, quote signature and booking validation remain.
// Road data is served by this company primary geo proxy.
import * as old from './fare-legacy.js';
import {fixedCustomerFare} from './fixed-fare.js';
import {geoEnabled,geoConfig,geoFetch} from './client.js';
export * from './fare-legacy.js';
const fail=()=>{throw new old.FareQuoteError('Self-hosted road routing is unavailable; refresh before booking','CUSTOMER_ROUTE_UNAVAILABLE',503);};
export async function fetchCustomerRoadRoute(api,cid,uuid,start,end,encode){
 if(!geoEnabled())fail();
 const preference='fastest';
 const r=await geoFetch('/v1/route',{body:{start:{lat:start.lat,lng:start.lng},end:{lat:end.lat,lng:end.lng},preference}});
 if(!r.ok){
  let code;try{code=(await r.json()).code;}catch{}
  if(code==='ROUTE_POINT_OFF_ROAD')throw new old.FareQuoteError('စမှတ် သို့မဟုတ် ဆုံးမှတ် Pin ကို ကားဝင်နိုင်သောလမ်း / ဝင်ပေါက်အနီး ရွှေ့ပေးပါ။','CUSTOMER_ROUTE_POINT_OFF_ROAD',422);
  if(code==='NO_ROAD_ROUTE')throw new old.FareQuoteError('ရွေးထားသော နေရာနှစ်ခုကြား ကားသွားလမ်း မတွေ့ပါ။ Pin နေရာကို ပြန်စစ်ပါ။','CUSTOMER_ROUTE_NOT_CONNECTED',422);
  if(code==='OUTSIDE_COVERAGE')throw new old.FareQuoteError('ရွေးထားသော စမှတ် သို့မဟုတ် ဆုံးမှတ်သည် ရန်ကုန် ဝန်ဆောင်မှုဧရိယာ ပြင်ပဖြစ်နေပါသည်။ ရန်ကုန်မြို့တွင်း နေရာကို ရွေးပေးပါ။','CUSTOMER_ROUTE_OUTSIDE_COVERAGE',422);
  console.warn('geo route failed',{status:r.status,code:code||'UNKNOWN',start,end});
  fail();
 }
 const f=(await r.json()).features?.[0],points=f?.geometry?.coordinates,distance=Number(f?.properties?.summary?.distance),duration=Number(f?.properties?.summary?.duration);
 if(f?.geometry?.type!=='LineString'||!Array.isArray(points)||points.length<2||points.length>10000||!points.every(p=>Array.isArray(p)&&Number.isFinite(p[0])&&Number.isFinite(p[1])&&Math.abs(p[0])<=180&&Math.abs(p[1])<=90)||!Number.isFinite(distance)||distance<=0||distance>300000||!Number.isFinite(duration)||duration<0)fail();
 const encodedPolyline=encode(points.map(p=>[p[1],p[0]]));if(encodedPolyline.length>100000)fail();
 return {available:true,provider:'self-hosted-ors',encodedPolyline,distanceMeters:distance,duration:`${duration}s`,attribution:'openrouteservice | © OpenStreetMap contributors'};
}
export async function issueCustomerFareQuote(api,actor,body,encode){
 // Price the actual distance here in every configuration; hosted fallback is disabled.
 const points=old.customerQuotePoints(body),{tariff}=await old.customerTariff(api),time=Date.now(),fixed=points.dropoffLat!==undefined;
 const route=fixed?await fetchCustomerRoadRoute(api,actor.userId,points.orderDocumentId,{lat:points.pickupLat,lng:points.pickupLng},{lat:points.dropoffLat,lng:points.dropoffLng},encode):undefined;
 const startFare=tariff.startFare+old.customerVehicleSurchargeKs(points.requestedVehicleClass);
 const fare=fixed?fixedCustomerFare({distanceMeters:route.distanceMeters,startFare,ratePerKm:tariff.ratePerKm,adminCommission:tariff.adminCommissionKs}):{baseFareKs:0,adminCommissionKs:tariff.adminCommissionKs,totalFareKs:0,distanceMeters:0,startFare,ratePerKm:tariff.ratePerKm};
 const expiresAt=time+120000,quoteToken=old.signCustomerQuote({version:1,cid:actor.userId,sessionDocumentId:actor.sessionDocumentId,points,fare,fingerprint:tariff.fingerprint,issuedAt:time,expiresAt});
 return {fixed,requestedVehicleClass:points.requestedVehicleClass,quoteToken,expiresAt,...fare,...(route?{route}:{})};
}
