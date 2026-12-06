import crypto from 'node:crypto';
import {canonical,fail,uuid} from './engine.js';
const validSecret=secret=>/^[a-f0-9]{64}$/i.test(secret||'');
export function sign(message,secret){
 if(!validSecret(secret))throw Error('Federation requires its own 256-bit key');
 return crypto.createHmac('sha256',Buffer.from(secret,'hex')).update(canonical(message)).digest('hex');
}
export function verify(message,signature,{tenant,peer,secret,now=Date.now()}){
 if(!validSecret(secret))fail(503,'TRANSFER_NOT_CONFIGURED','Transfer is not configured');
 if(!message||message.sender!==peer||message.recipient!==tenant||!Number.isSafeInteger(message.sentAt)||Math.abs(now-message.sentAt)>120000||
  typeof message.nonce!=='string'||!/^[a-f0-9]{32}$/.test(message.nonce)||typeof message.id!=='string'||message.id.length>128||
  typeof message.kind!=='string'||message.kind.length>32||!message.data||typeof message.data!=='object'||
  typeof signature!=='string'||!/^[a-f0-9]{64}$/i.test(signature))fail(403,'TRANSFER_SIGNATURE_INVALID','Invalid peer authentication');
 const expected=sign(message,secret);
 if(!crypto.timingSafeEqual(Buffer.from(signature,'hex'),Buffer.from(expected,'hex')))fail(403,'TRANSFER_SIGNATURE_INVALID','Invalid peer authentication');
 return message;
}
export function createNetwork({tenant,peer,pool,secret,url,fetchImpl=globalThis.fetch}){
 const allowed={callme:'https://callme.kaitykoko.net/v1/federation/peer',mingalarpar:'https://api.kaitykoko.net/v1/federation/peer'};
 const relay='http://edge:8092/v1/federation/peer';
 const local=process.env.FEDERATION_LOCAL_TEST==='true'&&/\/[^/]+_test$/.test(new URL(process.env.DATABASE_URL).pathname)&&
  /^http:\/\/127\.0\.0\.1:[0-9]{2,5}\/v1\/federation\/peer$/.test(url);
 if(url!==allowed[peer]&&url!==relay&&!local)throw Error('Federation peer URL is not allowlisted');
 if(!validSecret(secret))throw Error('Federation key is missing');
 function envelope(message){return {...message,sender:tenant,recipient:peer,sentAt:Date.now(),nonce:crypto.randomBytes(16).toString('hex')};}
 async function authenticate(body,signature){
  verify(body,signature,{tenant,peer,secret});
  const r=await pool.query("INSERT INTO federation_nonce(sender,nonce,expires_at) VALUES($1,$2,now()+interval '10 minutes') ON CONFLICT DO NOTHING RETURNING nonce",[peer,body.nonce]);
  if(!r.rowCount)fail(409,'TRANSFER_REPLAY_DENIED','Peer request has already been used');return body;
 }
 async function call(message,{media=false}={}){
  const body=envelope(message),target=media?url.replace(/\/peer$/,'/peer-media'):url;
  let response;
  try{response=await fetchImpl(target,{method:'POST',redirect:'error',signal:AbortSignal.timeout(media?15000:3500),
   headers:{'Content-Type':'application/json','X-Federation-Signature':sign(body,secret)},body:canonical(body)});}
  catch{fail(503,'TRANSFER_PEER_UNAVAILABLE','The other company is temporarily unreachable. Transfer state is retained.');}
  if(!response.ok){let code='TRANSFER_PEER_UNAVAILABLE',msg='The other company could not confirm this operation. Refresh transfer status.';try{const b=await response.json(),v=b.type||b.code;if(/^(TRANSFER|ORDER_CANCEL|STAFF_CANCEL)_[A-Z0-9_]+$/.test(v||'')){code=v;if(typeof b.message==='string'&&b.message.trim()&&/^(ORDER_CANCEL|STAFF_CANCEL)_/.test(v))msg=b.message.trim().slice(0,240);}}catch{}
   fail([400,403,404,409,413].includes(response.status)?response.status:503,code,msg);}
  if(media){
   const max=30_000_000,length=Number(response.headers.get('content-length')||0);if(length>max)fail(413,'TRANSFER_MEDIA_TOO_LARGE','Media is too large');
   const chunks=[];let size=0;
   try{for await(const chunk of response.body){size+=chunk.length;if(size>max){await response.body.cancel().catch(()=>{});fail(413,'TRANSFER_MEDIA_TOO_LARGE','Media is too large');}chunks.push(chunk);}}
   catch(error){if(error.publicCode)throw error;fail(503,'TRANSFER_MEDIA_UNAVAILABLE','Media download failed');}
   return {bytes:Buffer.concat(chunks),mime:response.headers.get('content-type')||'application/octet-stream'};
  }
  const value=await response.json();if(value.ok!==true)fail(503,'TRANSFER_PEER_UNAVAILABLE','Peer confirmation was invalid');return value.result;
 }
 return {authenticate,send:message=>call(message),media:data=>call({id:uuid(),kind:'media',data},{media:true})};
}
