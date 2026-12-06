import crypto from 'node:crypto';
import {fixedCustomerFare} from './customer-fixed-fare-v1.js';
const digest=s=>crypto.createHash('sha256').update(s).digest('hex').slice(0,36);
const q=(method,attribute,values)=>JSON.stringify({method,...(attribute===undefined?{}:{attribute}),...(values===undefined?{}:{values})});
export class FareQuoteError extends Error {constructor(message,code,status=409){super(message);this.publicCode=code;this.status=status;}}
const fail=(message,code='CUSTOMER_QUOTE_INVALID',status=409)=>{throw new FareQuoteError(message,code,status);};
function money(v,name){if(typeof v!=='number'||!Number.isSafeInteger(v)||v<0||v>100000000)fail(`${name} price missing or invalid`,'CUSTOMER_PRICING_INVALID');return v;}
function matches(slot,minute){const a=slot.startTime*60,b=slot.endTime*60;return a<b?minute>=a&&minute<b:a>b?minute>=a||minute<b:Math.floor(minute/60)===slot.startTime;}
export function activeCustomerTariff(settings,time=Date.now()){
 const rate=money(settings.perKmRate,'perKmRate'),start=money(settings.extraChargeStart,'extraChargeStart'),commission=money(settings.adminOrderFee,'adminOrderFee');
 if(rate%10)fail('Price per Km must be divisible by 10','CUSTOMER_PRICING_INVALID');
 let slots;try{slots=JSON.parse(settings.customHoursPricing||'[]');}catch{fail('Invalid custom price slots','CUSTOMER_PRICING_INVALID');}
 if(!Array.isArray(slots)||slots.length>24)fail('Invalid custom price slots','CUSTOMER_PRICING_INVALID');
 for(const s of slots){if(!s||!Number.isInteger(s.startTime)||!Number.isInteger(s.endTime)||s.startTime<0||s.endTime<0||s.startTime>23||s.endTime>23)fail('Invalid custom price hours','CUSTOMER_PRICING_INVALID');money(s.perKmRate,'slot perKmRate');money(s.extraChargeStart,'slot extraChargeStart');if(s.perKmRate%10)fail('Invalid custom price rate','CUSTOMER_PRICING_INVALID');}
 for(let m=0;m<1440;m++)if(slots.filter(s=>matches(s,m)).length>1)fail('Custom price slots overlap','CUSTOMER_PRICING_INVALID');
 const date=new Date(time+390*60000),minute=date.getUTCHours()*60+date.getUTCMinutes(),slot=slots.findIndex(s=>matches(s,minute));
 const result={startFare:slot<0?start:slots[slot].extraChargeStart,ratePerKm:slot<0?rate:slots[slot].perKmRate,adminCommissionKs:commission};
 return {...result,fingerprint:crypto.createHash('sha256').update(JSON.stringify({settingsId:settings.$id,rate,start,commission,slots,slot,...result})).digest('hex')};
}
export function customerQuotePoints(body){
 if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(body.orderDocumentId||''))fail('Planned order UUID is required','CUSTOMER_ORDER_UUID_INVALID',400);
 const requestedVehicleClass=String(body.requestedVehicleClass??'').trim().toUpperCase();
 if(!['EV','FIELDER','EV_FIELDER','OTHERS'].includes(requestedVehicleClass))fail('Vehicle selection is required','VEHICLE_CLASS_INVALID',400);
 if(body.dispatchType!==undefined&&!['GLOBAL','DISTANCE'].includes(body.dispatchType))fail('Invalid dispatch type','DISPATCH_TYPE_INVALID',400);
 const dispatchType='DISTANCE'; // Customer bookings have no Global option/fallback.
 const coord=(v,min,max,name)=>{if(typeof v!=='number'||!Number.isFinite(v)||v<min||v>max)fail(`${name} is required`,'CUSTOMER_COORDINATES_INVALID',400);return v;};
 const pickupLat=coord(body.pickupLat,-90,90,'pickupLat'),pickupLng=coord(body.pickupLng,-180,180,'pickupLng');
 if(pickupLat===0&&pickupLng===0)fail('Real pickup is required','CUSTOMER_COORDINATES_INVALID',400);
 const destination=body.dropoffLat!==undefined&&body.dropoffLat!==null||body.dropoffLng!==undefined&&body.dropoffLng!==null;
 if(!destination)return {orderDocumentId:body.orderDocumentId,dispatchType,requestedVehicleClass,pickupLat,pickupLng};
 const dropoffLat=coord(body.dropoffLat,-90,90,'dropoffLat'),dropoffLng=coord(body.dropoffLng,-180,180,'dropoffLng');
 if(dropoffLat===0&&dropoffLng===0)fail('Real destination is required','CUSTOMER_COORDINATES_INVALID',400);
 return {orderDocumentId:body.orderDocumentId,dispatchType,requestedVehicleClass,pickupLat,pickupLng,dropoffLat,dropoffLng};
}
export function customerVehicleSurchargeKs(vehicleClass){return ['EV','FIELDER','EV_FIELDER'].includes(vehicleClass)?1000:0;}
export async function customerTariff(api,time=Date.now(),tx=""){
 const rows=await api.list('AppSettings',[q('limit',undefined,[2])],false,tx);
 if(rows.documents?.length!==1)fail('AppSettings must have exactly one document','CUSTOMER_PRICING_INVALID');
 return {settings:rows.documents[0],tariff:activeCustomerTariff(rows.documents[0],time)};
}
function secret(){const s=process.env.CALLMETAXI_CUSTOMER_QUOTE_SECRET;if(!/^[a-f0-9]{64}$/i.test(s||''))fail('Fare quote signing is not configured','CUSTOMER_QUOTE_NOT_CONFIGURED',503);return s;}
export function signCustomerQuote(payload){const encoded=Buffer.from(JSON.stringify(payload)).toString('base64url');return `${encoded}.${crypto.createHmac('sha256',secret()).update(encoded).digest('base64url')}`;}
export function verifyCustomerQuote(token,actor,points,tariff,time=Date.now()){
 if(typeof token!=='string'||token.length>12000)fail('Fare quote required');
 const parts=token.split('.');if(parts.length!==2)fail('Fare quote invalid');
 const mac=crypto.createHmac('sha256',secret()).update(parts[0]).digest();let received;try{received=Buffer.from(parts[1],'base64url');}catch{fail('Fare quote invalid');}
 if(received.length!==mac.length||!crypto.timingSafeEqual(mac,received))fail('Fare quote signature invalid');
 let p;try{p=JSON.parse(Buffer.from(parts[0],'base64url').toString());}catch{fail('Fare quote invalid');}
 if(p.version!==1||p.cid!==actor.userId||p.sessionDocumentId!==actor.sessionDocumentId||JSON.stringify(p.points)!==JSON.stringify(points))fail('Fare quote belongs to another booking');
 if(!Number.isSafeInteger(p.issuedAt)||!Number.isSafeInteger(p.expiresAt)||p.issuedAt>time||p.expiresAt<=time||p.expiresAt-p.issuedAt!==120000)fail('Fare quote expired','CUSTOMER_QUOTE_EXPIRED');
 if(p.fingerprint!==tariff.fingerprint)fail('Prices changed; refresh fare quote','CUSTOMER_QUOTE_PRICING_CHANGED');
 const expected=points.dropoffLat === undefined ? {baseFareKs:0,adminCommissionKs:tariff.adminCommissionKs,totalFareKs:0,distanceMeters:0,startFare:tariff.startFare+customerVehicleSurchargeKs(points.requestedVehicleClass),ratePerKm:tariff.ratePerKm} : fixedCustomerFare({distanceMeters:p.fare.distanceMeters,startFare:tariff.startFare+customerVehicleSurchargeKs(points.requestedVehicleClass),ratePerKm:tariff.ratePerKm,adminCommission:tariff.adminCommissionKs});
 if(JSON.stringify(p.fare)!==JSON.stringify(expected))fail('Fare quote financial snapshot invalid');
 return p.fare;
}
// One transaction lock serializes reservations. Known ring IDs use Appwrite's
// built-in document index; 25 inclusive hour buckets conservatively cover 24h.
export function customerRouteCounterId(kind,slot){return digest(`customer-ors-${kind}:${slot}`);}
export async function reserveCustomerRouteAttempt(api,cid,uuid,time=Date.now()){
 const minute=Math.floor(time/60000),hour=Math.floor(time/3600000),scopeId=digest(`customer-route:${cid}:${uuid}`),lockId=digest('customer-ors-reservation-lock');
 const minuteId=customerRouteCounterId('minute',minute%3),hourId=customerRouteCounterId('hour',hour%32);
 for(let retry=0;retry<8;retry++){
  const tx=await api.createTransaction();let committed=false;
  try{
   const lock=await api.maybeGet('SystemCounters',lockId,tx.$id),scope=await api.maybeGet('SystemCounters',scopeId,tx.$id);
   const hourRows=await Promise.all(Array.from({length:25},(_,i)=>api.maybeGet('SystemCounters',customerRouteCounterId('hour',(hour-i)%32),tx.$id)));
   const minuteRows=await Promise.all([minute,minute-1].map(m=>api.maybeGet('SystemCounters',customerRouteCounterId('minute',m%3),tx.$id)));
   if(Number(scope?.count||0)>=5)fail('This planned booking reached its 5 road-route attempts; GPS remains available','CUSTOMER_ROUTE_BOOKING_LIMIT',429);
   const day=hourRows.reduce((sum,b)=>{const h=Number(b?.counterName?.split(':')[1]);return sum+(h>=hour-24&&h<=hour?Number(b.count):0);},0);
   const rollingMinute=minuteRows.reduce((sum,b)=>{const m=Number(b?.counterName?.split(':')[1]);return sum+(m>=minute-1&&m<=minute?Number(b.count):0);},0);
   if(day>=1800||rollingMinute>=40)fail('Road-route provider quota reached; GPS remains available','CUSTOMER_ROUTE_PROVIDER_LIMIT',429);
   const oldMinute=minuteRows[0],oldHour=hourRows[0];
   const write=async(id,data,exists)=>exists?api.update('SystemCounters',id,data,tx.$id):api.create('SystemCounters',id,data,tx.$id);
   await write(lockId,{counterName:'customer-ors-lock',count:Number(lock?.count||0)+1},lock);
   await write(scopeId,{counterName:'customer-route-scope',count:Number(scope?.count||0)+1},scope);
   await write(minuteId,{counterName:`customer-ors-minute:${minute}`,count:(Number(oldMinute?.counterName?.split(':')[1])===minute?oldMinute.count:0)+1},oldMinute);
   await write(hourId,{counterName:`customer-ors-hour:${hour}`,count:(Number(oldHour?.counterName?.split(':')[1])===hour?oldHour.count:0)+1},oldHour);
   await api.commit(tx.$id);committed=true;return;
  }catch(e){if(!committed)try{await api.rollback(tx.$id);}catch{}if(e.status!==409&&e.code!==409||e instanceof FareQuoteError)throw e;if(retry===7)fail('Road-route reservation busy; retry','CUSTOMER_ROUTE_BUSY',429);}
 }
}
export async function fetchCustomerRoadRoute(api,cid,uuid,start,end,encode){
 const key=process.env.CALLMETAXI_ORS_API_KEY?.trim();if(!key)fail('Road routing is not configured','CUSTOMER_ROUTE_NOT_CONFIGURED',503);
 await reserveCustomerRouteAttempt(api,cid,uuid);
 try{
  const response=await fetch('https://api.heigit.org/openrouteservice/v2/directions/driving-car/geojson',{method:'POST',redirect:'error',signal:AbortSignal.timeout(5000),headers:{'Content-Type':'application/json',Authorization:key},body:JSON.stringify({coordinates:[[start.lng,start.lat],[end.lng,end.lat]],preference:'shortest',instructions:false,elevation:false})});
  if(!response.ok)fail(`Road-route provider rejected request (${response.status})`,'CUSTOMER_ROUTE_UNAVAILABLE',503);
  const f=(await response.json()).features?.[0],points=f?.geometry?.coordinates,distanceMeters=Number(f?.properties?.summary?.distance);
  if(f?.geometry?.type!=='LineString'||!Array.isArray(points)||points.length<2||points.length>10000||!points.every(p=>Array.isArray(p)&&Number.isFinite(p[0])&&Number.isFinite(p[1])&&Math.abs(p[0])<=180&&Math.abs(p[1])<=90)||!Number.isFinite(distanceMeters)||distanceMeters<=0||distanceMeters>2000000)fail('Road route invalid','CUSTOMER_ROUTE_UNAVAILABLE',503);
  const encodedPolyline=encode(points.map(p=>[p[1],p[0]]));if(encodedPolyline.length>100000)fail('Road route too large','CUSTOMER_ROUTE_UNAVAILABLE',503);
  return {available:true,provider:'openrouteservice',encodedPolyline,distanceMeters,duration:`${Number(f.properties?.summary?.duration)||0}s`,attribution:'openrouteservice | © OpenStreetMap contributors'};
 }catch(e){if(e instanceof FareQuoteError)throw e;fail('Road-route provider unavailable; GPS remains available','CUSTOMER_ROUTE_UNAVAILABLE',503);}
}
export async function issueCustomerFareQuote(api,actor,body,encode){
 const points=customerQuotePoints(body),{tariff}=await customerTariff(api),time=Date.now();
 if(points.dropoffLat===undefined){
  const fare={baseFareKs:0,adminCommissionKs:tariff.adminCommissionKs,totalFareKs:0,distanceMeters:0,startFare:tariff.startFare+customerVehicleSurchargeKs(points.requestedVehicleClass),ratePerKm:tariff.ratePerKm},expiresAt=time+120000;
  const quoteToken=signCustomerQuote({version:1,cid:actor.userId,sessionDocumentId:actor.sessionDocumentId,points,fare,fingerprint:tariff.fingerprint,issuedAt:time,expiresAt});
  return {fixed:false,requestedVehicleClass:points.requestedVehicleClass,quoteToken,expiresAt,...fare};
 }
 const route=await fetchCustomerRoadRoute(api,actor.userId,points.orderDocumentId,{lat:points.pickupLat,lng:points.pickupLng},{lat:points.dropoffLat,lng:points.dropoffLng},encode);
 const fare=fixedCustomerFare({distanceMeters:route.distanceMeters,startFare:tariff.startFare+customerVehicleSurchargeKs(points.requestedVehicleClass),ratePerKm:tariff.ratePerKm,adminCommission:tariff.adminCommissionKs}),expiresAt=time+120000;
 const quoteToken=signCustomerQuote({version:1,cid:actor.userId,sessionDocumentId:actor.sessionDocumentId,points,fare,fingerprint:tariff.fingerprint,issuedAt:time,expiresAt});
 return {fixed:true,requestedVehicleClass:points.requestedVehicleClass,quoteToken,expiresAt,...fare,route};
}
