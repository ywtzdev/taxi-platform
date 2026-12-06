import {check,shape,Denied} from './policy.js';
const normal=a=>{
  const role=String(a.role||'').toLowerCase().replace(/[\s_-]/g,'').replace(/role$/,'');
  return {...a,role,kind:role==='customer'?'customer':'user'};
};
export async function readableMedia(em,rawActor,bucket,id) {
  const meta=await em.fileGet(bucket,id);
  if(bucket==='AppGuideUsageImageV1')return meta;
  if(!rawActor||rawActor.kind==='anon')throw new Denied();
  const actor=normal(rawActor);
  if(['admin','superadmin','monitor'].includes(actor.role)||meta.owner_id===actor.$id)return meta;
  const needle=`/files/${id}/`;
  const ann=await em.sql(`SELECT 1 FROM app."AnnouncementV1" WHERE "audioFileId"=$1 OR position($2 in coalesce("audioUrl",''))>0 LIMIT 1`,[id,needle]);
  if(ann.rowCount)return meta;
  for(const [collection,fields] of [
    ['RideOrder',['audioBase64']],['ChatMessage',['imageBase64','audioBase64']],
    ['DriverProfile',['profileImageUrl','profilePicBase64']],['UserAccount',['profileImageUrl']],
    ['TopUpRecord',['slipUrl']],['CashWithdrawalV2',['payoutUrl']],
  ]) {
    const where=fields.map(k=>`position($1 in coalesce("${k}",''))>0`).join(' OR ');
    const rows=(await em.sql(`SELECT * FROM app."${collection}" WHERE ${where} LIMIT 100`,[needle])).rows.map(r=>em.doc(collection,r));
    if(!rows.length)continue;
    if(collection==='DriverProfile'&&actor.kind==='customer') {
      const ownTrip=await em.sql(`SELECT 1 FROM app."RideOrder" WHERE "creatorId"=$1 AND "acceptedBy"=ANY($2) LIMIT 1`,
        [actor.userId,rows.map(r=>String(r.phone||''))]);
      if(ownTrip.rowCount)return meta;
    }
    if(collection==='CashWithdrawalV2') {
      if(rows.some(r=>r.requesterAccountId===actor.$id))return meta;
      continue;
    }
    const decision=check('read',collection,actor,{queries:[]});
    let ctx={};
    if(decision.needsCustomerOrders) {
      const channels=rows.map(r=>r.channelId).filter(Boolean);
      const orders=await em.sql(`SELECT "$id" FROM app."RideOrder" WHERE "$id"=ANY($1) AND
        ("creatorId"=$2 OR "acceptedById"=$2 OR "createdBy"=$3 OR "acceptedBy"=$3)`,[channels,actor.userId,actor.phone]);
      ctx.customerOrders=new Set(orders.rows.map(r=>r.$id));
    }
    if(shape(rows,decision,actor,ctx).length)return meta;
  }
  throw new Denied();
}
export async function verifyMediaReferences(em,actor,value) {
  const seen=new Set();let nodes=0;
  async function visit(v,depth=0,key='') {
    if(++nodes>100000||depth>16)throw Object.assign(new Error('Payload structure exceeds limit'),{status:400,publicCode:'PAYLOAD_TOO_COMPLEX'});
    if(typeof v==='string') {
      const refs=[...v.matchAll(/\/storage\/buckets\/([A-Za-z0-9_-]+)\/files\/([A-Za-z0-9._-]+)\//g)].map(m=>[m[1],m[2]]);
      if(['payoutFileId','photoFileId'].includes(key)&&v)refs.push(['pickup_media_bucket',v]);
      for(const [bucket,id] of refs) {
        const ref=bucket+':'+id;if(seen.has(ref))continue;seen.add(ref);
        // Check BEFORE the new reference is inserted. Otherwise a caller could
        // copy another user's private URL into their own chat/profile to gain access.
        try{await readableMedia(em,actor,bucket,id);}catch{throw Object.assign(new Error('Media attachment is not readable by this account'),{status:403,publicCode:'MEDIA_ATTACHMENT_DENIED'});}
      }
    } else if(v&&typeof v==='object')for(const [k,item]of Object.entries(v))await visit(item,depth+1,k);
  }
  await visit(value);
}
