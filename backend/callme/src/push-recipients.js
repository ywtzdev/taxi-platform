// Bind token delivery to exactly one current, unbanned account. The resolver
// is tenant-specific because Call Me stores Customers in a separate collection.
export function recipientMessaging({send,resolve,onSuppress=()=>{}}){
 async function messagesFor(message){
  const tokens=message.tokens||[message.token],rows=await resolve(tokens),owners=new Map();
  for(const row of rows){const list=owners.get(row.token)||[];list.push(row);owners.set(row.token,list);}
  return tokens.map(token=>{
   const rows=owners.get(token)||[];if(rows.length!==1||!rows[0].phone||!rows[0].userId)return null;
   const account=rows[0],data=message.data||{};
   if(data.recipientPhone&&data.recipientPhone!==String(account.phone)||data.recipientUserId&&data.recipientUserId!==String(account.userId))return null;
   const copy={...message,token,data:{...data,recipientPhone:String(account.phone),recipientUserId:String(account.userId)}};delete copy.tokens;return copy;
  });
 }
 async function one(message){const [target]=await messagesFor(message);if(!target){onSuppress({token:message?.token||'',data:message?.data||{}});return 'suppressed-unbound-recipient';}return send(target);}
 async function batch(messages){
  if(!Array.isArray(messages)||messages.length>500)throw Error('FCM batch must contain at most 500 messages');
  if(!messages.length)return {successCount:0,failureCount:0,responses:[]};
  // Resolve every token in the batch in ONE database query (same as sendEachForMulticast) instead of N queries.
  const tokens=[...new Set(messages.map(m=>m?.token).filter(t=>typeof t==='string'&&t))];
  const rows=tokens.length?await resolve(tokens):[];
  const owners=new Map();
  for(const row of rows){const list=owners.get(row.token)||[];list.push(row);owners.set(row.token,list);}
  const targets=messages.map(message=>{
   const token=message?.token,list=typeof token==='string'&&token?(owners.get(token)||[]):[];
   if(list.length!==1||!list[0].phone||!list[0].userId)return null;
   const account=list[0],data=message.data||{};
   if(data.recipientPhone&&data.recipientPhone!==String(account.phone)||data.recipientUserId&&data.recipientUserId!==String(account.userId))return null;
   const copy={...message,token,data:{...data,recipientPhone:String(account.phone),recipientUserId:String(account.userId)}};delete copy.tokens;return copy;
  });
  const responses=new Array(targets.length);let next=0;
  await Promise.all(Array.from({length:Math.min(16,targets.length)},async()=>{
   for(;;){const i=next++;if(i>=targets.length)return;if(!targets[i]){onSuppress({token:messages[i]?.token||'',data:messages[i]?.data||{}});responses[i]={success:true,messageId:'suppressed-unbound-recipient'};continue;}
    try{responses[i]={success:true,messageId:await send(targets[i])};}catch(error){responses[i]={success:false,error};}}
  }));
  const successCount=responses.filter(r=>r.success).length;return {successCount,failureCount:responses.length-successCount,responses};
 }
 return {send:one,sendEach:batch,async sendEachForMulticast(message){
  if(!Array.isArray(message.tokens)||message.tokens.length>500)throw Error('Invalid FCM token batch');
  const targets=await messagesFor(message);
  // Resolve a multicast in one query, then preserve token/response ordering.
  const responses=new Array(targets.length);let next=0;
  await Promise.all(Array.from({length:Math.min(16,targets.length)},async()=>{
   for(;;){const i=next++;if(i>=targets.length)return;if(!targets[i]){onSuppress({token:message.tokens[i]||'',data:message.data||{}});responses[i]={success:true,messageId:'suppressed-unbound-recipient'};continue;}
    try{responses[i]={success:true,messageId:await send(targets[i])};}catch(error){responses[i]={success:false,error};}}
  }));
  const successCount=responses.filter(r=>r.success).length;return {successCount,failureCount:responses.length-successCount,responses};
 }};
}
