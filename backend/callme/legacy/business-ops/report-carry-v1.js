import crypto from 'node:crypto';
import {readFileSync} from 'node:fs';
export const contract=JSON.parse(readFileSync(new URL('./report-contract-v1.json',import.meta.url),'utf8'));
export const CARRY=contract.collection;
export const enabled=()=>process.env.CALLME_REPORT_CARRY_ENABLED==='yes';
const q=(method,attribute,values)=>JSON.stringify({method,...(attribute===undefined?{}:{attribute}),...(values===undefined?{}:{values})});
const fail=code=>{throw Object.assign(new Error(code),{publicCode:code,status:409});};
export function projectReportRow(kind,row){
 if(!contract.fields[kind]||!row||typeof row.$id!=='string'||!row.$id)fail('REPORT_FACT_ID_INVALID');
 const data={};
 for(const field of contract.fields[kind])if(Object.hasOwn(row,field))data[field]=structuredClone(row[field]);
 if(kind==='TripRecord'&&Object.hasOwn(data,'extraChargesMap')){
  const extra=typeof data.extraChargesMap==='string'?JSON.parse(data.extraChargesMap||'{}'):data.extraChargesMap;
  const debit=extra?.__callmetaxiFareAuditV13?.financialAppCommissionDebit;
  data.extraChargesMap=Number.isSafeInteger(debit)&&debit>=0?JSON.stringify({__callmetaxiFareAuditV13:{financialAppCommissionDebit:debit}}):'{}';
 }
 return {$id:row.$id,...data,...(row.$updatedAt?{$updatedAt:row.$updatedAt}:{})};
}
export const factId=(kind,id)=>crypto.createHash('sha256').update(kind+'\0'+id).digest('hex').slice(0,36);
export function makeFact(kind,row){
 const projected=projectReportRow(kind,row),sourceId=projected.$id;
 const payload=JSON.stringify({schemaVersion:1,kind,sourceId,row:projected});
 if(Buffer.byteLength(payload)>contract.maxPayloadBytes)fail('REPORT_FACT_TOO_LARGE');
 return {$id:factId(kind,sourceId),kind,sourceId,payload,sha256:crypto.createHash('sha256').update(payload).digest('hex')};
}
export function unpackFact(fact){
 if(!contract.fields[fact?.kind]||typeof fact.payload!=='string'||Buffer.byteLength(fact.payload)>contract.maxPayloadBytes)fail('REPORT_FACT_INVALID');
 if(crypto.createHash('sha256').update(fact.payload).digest('hex')!==fact.sha256)fail('REPORT_FACT_CHECKSUM_INVALID');
 const body=JSON.parse(fact.payload);
 if(body.schemaVersion!==1||body.kind!==fact.kind||body.sourceId!==fact.sourceId||body.row?.$id!==fact.sourceId||fact.$id!==factId(fact.kind,fact.sourceId))fail('REPORT_FACT_ID_MISMATCH');
 const allowed=new Set(['$id','$updatedAt',...contract.fields[fact.kind]]);
 if(Object.keys(body.row).some(k=>!allowed.has(k)))fail('REPORT_FACT_UNEXPECTED_FIELD');
 return body.row;
}
export async function readAll(api,kind,queries=[]){
 const output=[],seen=new Set();let cursor='';
 while(true){
  const page=await api.list(kind,[...queries,q('orderAsc','$id'),q('limit',undefined,[500]),...(cursor?[q('cursorAfter',undefined,[cursor])]:[])]);
  if(!Array.isArray(page.documents))fail('REPORT_PAGE_INVALID');
  for(const row of page.documents){if(seen.has(row.$id))fail('REPORT_CURSOR_DID_NOT_ADVANCE');seen.add(row.$id);output.push(row);}
  if(output.length>contract.maxRowsPerKind)fail('REPORT_CARRY_LIMIT_REACHED_USE_PARTITIONED_ROLLUPS');
  if(page.documents.length<500)return output;
  cursor=page.documents.at(-1)?.$id;if(!cursor)fail('REPORT_CURSOR_DID_NOT_ADVANCE');
 }
}
export function applyQueries(input,rawQueries){
 const queries=rawQueries.map(v=>typeof v==='string'?JSON.parse(v):v);let rows=[...input];
 for(const x of queries){const a=x.attribute,v=x.values||[];
  switch(x.method){
   case 'equal':rows=rows.filter(r=>v.includes(r[a]));break;
   case 'greaterThanEqual':rows=rows.filter(r=>r[a]>=v[0]);break;
   case 'lessThanEqual':rows=rows.filter(r=>r[a]<=v[0]);break;
   case 'greaterThan':rows=rows.filter(r=>r[a]>v[0]);break;
   case 'lessThan':rows=rows.filter(r=>r[a]<v[0]);break;
   case 'orderAsc':case 'orderDesc':case 'limit':case 'offset':case 'cursorAfter':case 'select':break;
   default:fail('REPORT_QUERY_NOT_SUPPORTED');
  }
 }
 const total=rows.length,order=queries.filter(x=>['orderAsc','orderDesc'].includes(x.method));
 rows.sort((a,b)=>{for(const x of order){const av=a[x.attribute],bv=b[x.attribute],n=av<bv?-1:av>bv?1:0;if(n)return x.method==='orderDesc'?-n:n;}return a.$id.localeCompare(b.$id);});
 const cursor=queries.find(x=>x.method==='cursorAfter');if(cursor){const at=rows.findIndex(r=>r.$id===cursor.values[0]);if(at<0)fail('REPORT_CURSOR_INVALID');rows=rows.slice(at+1);}
 const offset=queries.find(x=>x.method==='offset');if(offset)rows=rows.slice(Number(offset.values[0]));
 const limit=queries.find(x=>x.method==='limit');if(limit)rows=rows.slice(0,Number(limit.values[0]));
 const select=queries.find(x=>x.method==='select');if(select)rows=rows.map(r=>Object.fromEntries(Object.entries(r).filter(([k])=>k.startsWith('$')||select.values.includes(k))));
 return {documents:rows,total};
}
/** Only install on an authenticated report path. Never wrap settlement/money writes. */
export function withReportArchive(api,force=enabled()){
 if(!force)return api;
 const loads=new Map();
 let readiness;
 const ready=()=>readiness??=(async()=>{
  const record=await api.get(CARRY,'ready');
  if(record.kind!=='__manifest'||record.sourceId!=='ready'||typeof record.payload!=='string'||crypto.createHash('sha256').update(record.payload).digest('hex')!==record.sha256)fail('REPORT_ARCHIVE_NOT_VERIFIED');
  const body=JSON.parse(record.payload);
  if(body.schemaVersion!==1||body.state!=='READY'||typeof body.datasetId!=='string')fail('REPORT_ARCHIVE_NOT_VERIFIED');
 })();
 const load=kind=>{
  if(!loads.has(kind))loads.set(kind,(async()=>{
   await ready();
   const archived=await readAll(api,CARRY,[q('equal','kind',[kind])]);
   const merged=new Map();for(const fact of archived){const row=unpackFact(fact);if(merged.has(row.$id))fail('DUPLICATE_REPORT_FACT');merged.set(row.$id,row);}
   // Active records win: pending requests/redeems can change after an older archive.
   for(const row of await readAll(api,kind))merged.set(row.$id,row);
   if(merged.size>contract.maxRowsPerKind)fail('REPORT_CARRY_LIMIT_REACHED_USE_PARTITIONED_ROLLUPS');
   return [...merged.values()];
  })());
  return loads.get(kind);
 };
 return new Proxy(api,{get(target,key){
  if(key==='list')return async(kind,queries=[],total=false,tx='')=>{
   if(!contract.fields[kind])return target.list(kind,queries,total,tx);
   if(tx)fail('REPORT_ARCHIVE_CANNOT_JOIN_WRITE_TRANSACTION');
   return applyQueries(await load(kind),queries);
  };
  const value=Reflect.get(target,key);return typeof value==='function'?value.bind(target):value;
 }});
}
const money=value=>{const n=Number(value||0);if(!Number.isSafeInteger(n))fail('REPORT_AMOUNT_INVALID');return Math.max(0,n);};
const timestamp=value=>{const n=Number(value||0);return n>0&&n<100000000000?n*1000:n;};
// CALLME_PERSONAL_SCOPED_HISTORY_V1
async function personalScopedTripRows(api,targetId,targetPhone,startAt,endAt){
 // Keep the verified archive path unchanged if enabled in another deployment.
 if(enabled())return readAll(withReportArchive(api),'TripRecord');
 const periods=[
  [Math.max(100000000000,startAt),endAt],
  [Math.max(1,Math.ceil(startAt/1000)),Math.min(100000000000,Math.ceil(endAt/1000))]
 ].filter(([lo,hi])=>lo<hi);
 const selectors=[];
 if(targetId)selectors.push(['driverId',targetId]);
 if(targetPhone)selectors.push(['driverPhone',targetPhone]);
 const fields=['$id','driverId','driverPhone','timestamp','distance','cost','isManualTrip','isDongOrder',
  'isAdminOrder','appCommission','adminOrderCommission','serviceFee','domeFee','customServiceFee'];
 const rows=new Map();
 for(const [field,value] of selectors)for(const [lo,hi] of periods){
  let cursor='';const seen=new Set();
  while(true){
   const queries=[q('equal',field,[value]),q('greaterThanEqual','timestamp',[lo]),
    q('lessThan','timestamp',[hi]),q('select',undefined,fields),q('orderAsc','$id'),
    q('limit',undefined,[200]),...(cursor?[q('cursorAfter',undefined,[cursor])]:[])];
   const page=await api.list('TripRecord',queries);
   if(!page||!Array.isArray(page.documents))fail('REPORT_PAGE_INVALID');
   if(!page.documents.length)break;
   for(const row of page.documents){
    if(typeof row.$id!=='string'||!row.$id||seen.has(row.$id))fail('REPORT_CURSOR_DID_NOT_ADVANCE');
    seen.add(row.$id);
    // Phone fallback applies only to legacy rows without an authoritative driverId.
    const owned=row.driverId?String(row.driverId)===targetId:!!targetPhone&&String(row.driverPhone||'')===targetPhone;
    if(owned&&timestamp(row.timestamp)>0&&timestamp(row.timestamp)>=startAt&&timestamp(row.timestamp)<endAt)rows.set(row.$id,row);
    if(rows.size>contract.maxRowsPerKind)fail('REPORT_CARRY_LIMIT_REACHED_USE_PARTITIONED_ROLLUPS');
   }
   const next=page.documents.at(-1)?.$id;
   if(!next||next===cursor)fail('REPORT_CURSOR_DID_NOT_ADVANCE');
   cursor=next;
   // Read until empty: a short page may reflect a server-side cap.
  }
 }
 return [...rows.values()];
}

export async function personalCarryReport(api,actor,body){
 const role=String(actor.role||'').replace(/[ _]/g,'').toLowerCase();
 const staff=['admin','superadmin','monitor'].includes(role);
 const userId=String(body.userId||actor.userId||'').trim(),phone=String(body.phone||actor.phone||'').trim();
 if(!staff&&((userId&&userId!==String(actor.userId||''))||(phone&&phone!==String(actor.phone||''))))fail('REPORT_TARGET_FORBIDDEN');
 if(!userId&&!phone)fail('REPORT_TARGET_MISSING');
 let target=actor;
 if(staff){
  const result=await api.list('UserAccount',[q('equal',userId?'userId':'phone',[userId||phone]),q('limit',undefined,[2])]);
  if(result.documents?.length!==1)fail('REPORT_TARGET_IDENTITY_NOT_UNIQUE');
  target=result.documents[0];
  if((userId&&String(target.userId||'')!==userId)||(phone&&String(target.phone||'')!==phone))fail('REPORT_TARGET_IDENTITY_MISMATCH');
 }
 const targetId=String(target.userId||''),targetPhone=String(target.phone||'');
 const startAt=Number(body.startAt),endAt=Number(body.endAt);
 if(!Number.isSafeInteger(startAt)||!Number.isSafeInteger(endAt)||startAt<0||endAt<startAt)fail('REPORT_RANGE_INVALID');
 const rows=(await personalScopedTripRows(api,targetId,targetPhone,startAt,endAt)).filter(r=>(r.driverId?String(r.driverId)===targetId:String(r.driverPhone||'')===targetPhone)&&timestamp(r.timestamp)>0&&timestamp(r.timestamp)>=startAt&&timestamp(r.timestamp)<endAt);
 const out={startAt,endAt,totalTrips:rows.length,totalKilometers:0,appTrips:0,manualTrips:0,meterTrips:0,dongTrips:0,totalFare:0,appOrderFare:0,manualFare:0,appOrderDeductions:0,manualDeductions:0,appCommissionPaid:0,adminCommissionPaid:0,driverCommissionPaid:0,domeFeePaid:0,customCommissionReceiptOnly:0};
 for(const row of rows){
  const manual=row.isManualTrip===true,dong=row.isDongOrder===true,admin=row.isAdminOrder===true;
  const fare=money(row.cost),app=money(row.appCommission),adm=money(row.adminOrderCommission),driver=money(row.serviceFee),dome=money(row.domeFee);
  const deduction=app+(manual?adm:dong?dome+(admin?adm:driver):admin?adm:driver);
  out.totalKilometers+=Math.max(0,Number(row.distance)||0);out.totalFare+=fare;
  out[manual?'manualTrips':'appTrips']++;out[dong?'dongTrips':'meterTrips']++;
  out[manual?'manualFare':'appOrderFare']+=fare;out[manual?'manualDeductions':'appOrderDeductions']+=deduction;
  out.appCommissionPaid+=app;if(manual||admin)out.adminCommissionPaid+=adm;if(!manual&&!admin)out.driverCommissionPaid+=driver;if(!manual&&dong)out.domeFeePaid+=dome;
  out.customCommissionReceiptOnly+=money(row.customServiceFee);
 }
 out.totalDeductions=out.appOrderDeductions+out.manualDeductions;
 out.appOrderNetFare=out.appOrderFare-out.appOrderDeductions;out.manualNetFare=out.manualFare-out.manualDeductions;out.netFareAfterDeductions=out.totalFare-out.totalDeductions;
 if(Object.entries(out).some(([k,v])=>k!=='totalKilometers'&&!Number.isSafeInteger(v)))fail('REPORT_TOTAL_EXCEEDS_SAFE_INTEGER');
 return out;
}
