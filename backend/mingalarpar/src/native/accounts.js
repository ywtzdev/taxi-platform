// Server-owned replacements for former client-side multi-document account writes.
import {verifyProof} from '../credentials.js';
import {legacy} from '../compat/functions.js';
import crypto from 'node:crypto';
import {assertPhoneAvailable} from './phone-bans.js';
const text=v=>String(v??'').trim();
const role=a=>text(a?.role).toLowerCase().replace(/[\s_-]/g,'').replace(/role$/,'');
const fail=(status,code,message)=>{throw Object.assign(new Error(message),{status,publicCode:code});};
const proof=value=>{if(!/^[a-f0-9]{64}$/i.test(text(value)))fail(400,'INVALID_PASSCODE_PROOF','A SHA-256 passcode proof is required');return text(value);};
const field=(value,name,max,required=false)=>{const s=text(value);if(s.length>max||(required&&!s))fail(400,'INVALID_ACCOUNT_INPUT',`Invalid ${name}`);return s;};
const manager=actor=>{if(!['superadmin','admin'].includes(role(actor)))fail(403,'ACCOUNT_MANAGER_REQUIRED','Account manager permission is required');};
async function audit(ctx,actor,action,target,detail={}) {
  // Deliberate allow-list at each call site: no credentials, tokens or full payloads.
  await ctx.client.query('INSERT INTO backend_audit(actor_id,action,target_id,detail) VALUES($1,$2,$3,$4)',[actor?.$id||'applicant',action,target,detail]);
}
async function lockAccount(ctx,id) {
  const rows=await ctx.client.query('SELECT "$id" FROM app."UserAccount" WHERE "$id"=$1 FOR UPDATE',[field(id,'accountId',64,true)]);
  if(!rows.rowCount)fail(404,'ACCOUNT_NOT_FOUND','Account not found');
  return ctx.em.get('UserAccount',id);
}
async function mutableAccount(ctx,id,body={}) {
  const account=await lockAccount(ctx,id);
  if((await ctx.client.query('SELECT 1 FROM backend_account_archive WHERE account_id=$1',[account.$id])).rowCount)
    fail(409,'ACCOUNT_ARCHIVED','Archived accounts cannot be modified');
  if(body.expectedEpochMs!=null && Number(body.expectedEpochMs)!==Date.parse(account.$updatedAt))
    fail(409,'ACCOUNT_STATE_CHANGED','Account changed; reload and try again');
  return account;
}
async function noActiveOrder(ctx,account) {
  const active=await ctx.client.query(`SELECT 1 FROM app."RideOrder" WHERE
    ("creatorId"=$1 OR "acceptedById"=$1 OR "createdBy"=$2 OR "acceptedBy"=$2)
    AND lower(coalesce(status,'')) IN ('pending','scheduled','accepted','assigned','active','started','driving','in_progress') LIMIT 1`,[account.userId,account.phone]);
  if(active.rowCount)fail(409,'ACCOUNT_HAS_ACTIVE_ORDER','Complete or cancel active orders before changing this account');
}
async function revokeSessions(ctx,account) {
  for(const collection of ['LegacySessionV2','CustomerSession']) {
    const rows=await ctx.client.query(`SELECT "$id" FROM app."${collection}" WHERE "accountDocumentId"=$1 AND revoked IS DISTINCT FROM true`,[account.$id]);
    for(const row of rows.rows)await ctx.em.update(collection,row.$id,{revoked:true});
  }
}
function mayManage(actor,target) {
  manager(actor);
  if(target.$id===actor.$id || role(target)==='superadmin' || (role(actor)!=='superadmin' && role(target)==='admin'))
    fail(403,'ACCOUNT_AUTHORITY_DENIED','Cannot administratively change this account');
}
function mayResetOrBan(actor,target) {
  if(role(actor)==='monitor') {
    if(target.$id===actor.$id||!['driver','customer'].includes(role(target)))
      fail(403,'ACCOUNT_AUTHORITY_DENIED','Monitor may only reset or suspend Driver and Customer accounts');
    return;
  }
  mayManage(actor,target);
}
export async function submitRegistration(ctx,_actor,body) {
  const phone=field(body.phone,'phone',32,true);
  if(!/^\+?\d{7,15}$/.test(phone))fail(400,'INVALID_PHONE','Invalid phone');
  const passcode=proof(body.passcodeProof),selectedRole=field(body.requestedRole||'Driver','requestedRole',30);
  if(!['Driver','Customer'].includes(selectedRole))fail(400,'INVALID_REQUESTED_ROLE','Only Driver or Customer may self-register');
  const vehicleClass=field(body.vehicleClass,'vehicleClass',20,true);
  if(!['FIELDER','EV','OTHERS'].includes(vehicleClass))fail(400,'INVALID_VEHICLE_CLASS','Choose a valid Mingalarpar vehicle class');
  await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['registration:'+phone]);
  await assertPhoneAvailable((t,p)=>ctx.client.query(t,p),phone);
  if((await ctx.client.query('SELECT 1 FROM app."UserAccount" WHERE phone=$1',[phone])).rowCount)
    fail(409,'PHONE_REGISTERED','This phone already has an account');
  const oldRows=await ctx.client.query('SELECT "$id" FROM app."RegistrationRequest" WHERE phone=$1 FOR UPDATE',[phone]);
  const old=oldRows.rowCount?await ctx.em.get('RegistrationRequest',oldRows.rows[0].$id):null;
  if(old) {
    if(!await verifyProof(old.passcode,text(body.previousPasscodeProof||passcode)))fail(409,'REGISTRATION_EXISTS','A registration already exists');
    if(text(old.status).toLowerCase()==='pending')return {requestId:old.$id,status:'pending',duplicate:true};
    if(text(old.status).toLowerCase()!=='declined')fail(409,'REGISTRATION_EXISTS','A registration already exists');
  }
  const data={phone,passcode,name:field(body.name,'name',100,true),selectedRole,vehicleClass,
    licenseNo:field(body.licenseNo,'licenseNo',100),carType:field(body.carType,'carType',100),
    carNo:field(body.carNo,'carNo',100),township:field(body.township,'township',100),hasCng:body.hasCng===true,
    fcmToken:field(body.fcmToken,'fcmToken',4096),status:'pending',initialWallet:0,userId:'',
    requestedAt:Date.now(),reviewedAt:0,reviewedBy:'',declineReason:''};
  const request=old?await ctx.em.update('RegistrationRequest',old.$id,data):await ctx.em.create('RegistrationRequest','unique()',data);
  await audit(ctx,null,'REGISTRATION_SUBMITTED',request.$id,{requestedRole:selectedRole,reapplication:!!old});
  return {requestId:request.$id,status:'pending',duplicate:false};
}
async function reviewRegistration(ctx,actor,body) {
  const actorRole=role(actor);
  if(!['superadmin','admin','monitor'].includes(actorRole))fail(403,'ACCOUNT_MANAGER_REQUIRED','Account manager permission is required');
  const id=field(body.requestId,'requestId',64,true);
  const decision=field(body.decision,'decision',20).toLowerCase();
  if(!['approve','decline'].includes(decision))fail(400,'INVALID_DECISION','Use approve or decline');
  const row=await ctx.client.query('SELECT "$id" FROM app."RegistrationRequest" WHERE "$id"=$1 FOR UPDATE',[id]);
  if(!row.rowCount)fail(404,'REGISTRATION_NOT_FOUND','Registration not found');
  const request=await ctx.em.get('RegistrationRequest',id);
  if(text(request.status).toLowerCase()!=='pending') {
    if((decision==='approve'&&request.status==='approved')||(decision==='decline'&&request.status==='declined'))
      return {requestId:id,status:request.status,userId:request.userId,duplicate:true};
    fail(409,'REGISTRATION_ALREADY_REVIEWED','Registration has already been reviewed');
  }
  const review={reviewedAt:Date.now(),reviewedBy:text(actor.userId),declineReason:''};
  if(decision==='decline') {
    review.declineReason=field(body.reason,'reason',500,true);
    await ctx.em.update('RegistrationRequest',id,{...review,status:'declined'});
    await audit(ctx,actor,'REGISTRATION_DECLINED',id);
    return {requestId:id,status:'declined',duplicate:false};
  }
  const selectedRole=text(body.selectedRole||request.selectedRole);
  if(actorRole==='monitor'&&!['Driver','Customer'].includes(selectedRole))
    fail(403,'REGISTRATION_ROLE_DENIED','Monitor may only approve Driver or Customer registrations');
  if(!['Driver','Customer','Admin','Monitor'].includes(selectedRole) || (selectedRole==='Admin'&&actorRole!=='superadmin'))
    fail(403,'REGISTRATION_ROLE_DENIED','Role approval is not allowed');
  const requestedWallet=Number(body.initialWallet||0);
  if(!Number.isSafeInteger(requestedWallet)||requestedWallet<0||requestedWallet>100000000)fail(400,'INVALID_INITIAL_WALLET','Invalid initial wallet');
  if(actorRole==='monitor'&&requestedWallet>0)
    fail(403,'MONITOR_TOPUP_FORBIDDEN','Monitor is not allowed to add initial wallet balance');
  const wallet=(selectedRole==='Driver'&&actorRole!=='monitor')?requestedWallet:0;
  await assertPhoneAvailable((t,p)=>ctx.client.query(t,p),request.phone);
  if((await ctx.client.query('SELECT 1 FROM app."UserAccount" WHERE phone=$1',[request.phone])).rowCount)
    fail(409,'PHONE_REGISTERED','This phone already has an account');
  await ctx.client.query('SELECT pg_advisory_xact_lock(hashtextextended($1,0))',['mingalar-numeric-user-id']);
  // All staff-approved accounts use the same numeric ID policy as RegistrationRepository.
  const identity=await legacy().allocateIdentity(ctx.api,'numeric',true);
  const account=await ctx.em.create('UserAccount','unique()',{
    phone:request.phone,passcode:request.passcode,role:selectedRole,userId:identity.userId,name:request.name,
    firstLogin:false,balance:wallet,coinBalance:0,customerTripBalance:0,
    vehicleClass:request.vehicleClass,bannedUntil:0,fcmToken:request.fcmToken||''});
  if(selectedRole==='Driver') {
    const profiles=(await ctx.client.query('SELECT "$id" FROM app."DriverProfile" WHERE phone=$1',[request.phone])).rows;
    if(profiles.length>1)fail(409,'PROFILE_AMBIGUOUS','Duplicate driver profiles must be reconciled');
    const data={phone:request.phone,name:request.name,licenseNo:request.licenseNo||'',carType:request.carType||'',
      carNo:request.carNo||'',township:request.township||'',hasCng:request.hasCng===true,
      vehicleClass:request.vehicleClass,profilePicBase64:'',profileImageUrl:''};
    if(profiles.length)await ctx.em.update('DriverProfile',profiles[0].$id,data);
    else await ctx.em.create('DriverProfile','unique()',data);
  }
  if(wallet)await ctx.em.create('WalletHistory','unique()',{userId:identity.userId,amount:wallet,type:'initial_wallet',
    description:'Registration initial wallet',timestamp:Date.now()});
  await ctx.em.update('RegistrationRequest',id,{...review,status:'approved',selectedRole,initialWallet:wallet,userId:identity.userId});
  if(identity.reservationId)await ctx.em.delete('SystemCounters',identity.reservationId);
  await audit(ctx,actor,'REGISTRATION_APPROVED',account.$id,{requestId:id,role:selectedRole,initialWallet:wallet});
  return {requestId:id,status:'approved',accountId:account.$id,userId:identity.userId,role:selectedRole,initialWallet:wallet,duplicate:false};
}
async function changePasscode(ctx,actor,body) {
  const account=await lockAccount(ctx,actor.$id);
  if(!await verifyProof(account.passcode,proof(body.oldPasscodeProof)))fail(403,'PASSCODE_INVALID','Current passcode is incorrect');
  await ctx.em.update('UserAccount',account.$id,{passcode:proof(body.newPasscodeProof),firstLogin:false});
  await revokeSessions(ctx,account);await audit(ctx,actor,'ACCOUNT_PASSCODE_CHANGED',account.$id);
  return {changed:true,loginRequired:true};
}
async function resetPasscode(ctx,actor,body) {
  const account=await mutableAccount(ctx,body.accountId,body);mayResetOrBan(actor,account);
  const reason=field(body.reason,'reason',500,true);
  await ctx.em.update('UserAccount',account.$id,{passcode:proof(body.newPasscodeProof),firstLogin:true});
  await revokeSessions(ctx,account);await audit(ctx,actor,'ACCOUNT_ADMIN_PASSWORD_RESET',account.$id,{reason});
  return {changed:true,loginRequired:true};
}
async function setBan(ctx,actor,body) {
  const account=await mutableAccount(ctx,body.accountId,body);mayResetOrBan(actor,account);
  const until=Number(body.bannedUntil),reason=field(body.reason,'reason',500,true);
  if(!Number.isSafeInteger(until)||until<0||until>Date.now()+366*86400000)fail(400,'INVALID_BAN_TIME','Invalid ban time');
  await ctx.em.update('UserAccount',account.$id,{bannedUntil:until});
  if(until>Date.now())await revokeSessions(ctx,account);
  await audit(ctx,actor,'ACCOUNT_ADMIN_BAN_SET',account.$id,{bannedUntil:until,reason});
  await ctx.em.create('ChatMessage','unique()',{customId:crypto.randomUUID(),chatCategory:'support_chats',channelId:account.phone,
    senderId:'system',senderPhone:'Admin',senderName:'System Auto Message',senderRole:'Admin',type:'text',timestamp:Date.now(),
    text:until>Date.now()?'🚫 အသိပေးချက်: သင့်အကောင့်အား ယာယီပိတ်ပင် (Ban) လိုက်ပါသည်။':'✅ အသိပေးချက်: သင့်အကောင့်အား ပြန်လည်ဖွင့်ပေးလိုက်ပါပြီ။'});
  return {accountId:account.$id,bannedUntil:until};
}
async function registrationStatus(ctx,_actor,body) {
  const rows=await ctx.client.query('SELECT "$id" FROM app."RegistrationRequest" WHERE phone=$1',[field(body.phone,'phone',32,true)]);
  if(rows.rowCount!==1)return {status:null};
  const request=await ctx.em.get('RegistrationRequest',rows.rows[0].$id);
  if(!await verifyProof(request.passcode,proof(body.passcodeProof)))return {status:null};
  return {status:request.status};
}
export const PUBLIC_ACCOUNT_HANDLERS={PUBLIC_REGISTRATION_SUBMIT:submitRegistration,PUBLIC_REGISTRATION_STATUS:registrationStatus};
async function saveProfile(ctx,actor,body) {
  const account=await lockAccount(ctx,actor.$id);
  if(role(account)==='customer')fail(403,'DRIVER_PROFILE_DENIED','Use the customer profile command');
  if(body.phone!=null&&text(body.phone)!==text(account.phone))fail(403,'PROFILE_OWNER_MISMATCH','Profile is self only');
  const profiles=await ctx.client.query('SELECT "$id" FROM app."DriverProfile" WHERE phone=$1 FOR UPDATE',[account.phone]);
  if(profiles.rowCount>1)fail(409,'PROFILE_AMBIGUOUS','Duplicate profiles need review');
  const picture=field(body.picture,'picture',1000000);
  const isUrl=/^https:\/\//.test(picture);
  const fields={phone:account.phone,name:field(body.name,'name',100,true),licenseNo:field(body.licenseNo,'licenseNo',100),
    carType:field(body.carType,'carType',100,true),carNo:field(body.carNo,'carNo',50,true),
    township:field(body.township,'township',100),hasCng:body.hasCng===true,
    profilePicBase64:isUrl?'':picture,profileImageUrl:isUrl?field(picture,'pictureUrl',2000):''};
  let profile;
  if(profiles.rowCount)profile=await ctx.em.update('DriverProfile',profiles.rows[0].$id,fields);
  else profile=await ctx.em.create('DriverProfile','unique()',{...fields,vehicleClass:account.vehicleClass||''});
  const state=await legacy().profileVehicleUpdate(ctx.api,account,body);
  await ctx.em.update('DriverProfile',profile.$id,{vehicleClass:state.vehicleClass});
  await ctx.em.update('UserAccount',account.$id,{name:fields.name});
  await audit(ctx,actor,'PROFILE_SAVED',account.$id,{profileId:profile.$id,vehicleClass:state.vehicleClass});
  await ctx.client.query('DELETE FROM backend_account_vehicle_reset WHERE account_id=$1',[account.$id]);
  return {profileId:profile.$id,accountId:account.$id,name:fields.name,vehicleState:state};
}
// Owner rule (2026-11-15): Delete is a PERMANENT delete, as in Call Me. The account row goes away, so its phone
// may open a new account (Customer or Driver); orders, trips and wallet history keep their own phone/ID text.
// A permanent ban is kept by the ban registry, the User ID is retired (never reused) and the old approved
// registration no longer blocks a new application — all in the persistence layer (native/phone-bans.js).
// Accounts archived before this change are deleted the same way. Command names stay for app compatibility.
async function deleteAccount(ctx,actor,body) {
  const account=await lockAccount(ctx,body.accountId);mayManage(actor,account);
  const reason=field(body.reason,'reason',500,true);
  const active=await ctx.client.query(`SELECT 1 FROM app."RideOrder" WHERE
    ("creatorId"=$1 OR "acceptedById"=$1 OR "createdBy"=$2 OR "acceptedBy"=$2)
    AND lower(coalesce(status,'')) IN ('pending','scheduled','accepted','assigned','active','started','driving','in_progress') LIMIT 1`,[account.userId,account.phone]);
  if(active.rowCount)fail(409,'ACCOUNT_HAS_ACTIVE_ORDER','Complete or cancel this account’s active orders before deleting');
  await revokeSessions(ctx,account);
  const wasArchived=(await ctx.client.query('DELETE FROM backend_account_archive WHERE account_id=$1 RETURNING 1',[account.$id])).rowCount>0;
  // An old archive suspension is not a ban: clear it so deleting does not record a phone ban.
  if(wasArchived)await ctx.client.query('UPDATE app."UserAccount" SET "bannedUntil"=0 WHERE "$id"=$1',[account.$id]);
  await ctx.client.query('DELETE FROM backend_account_vehicle_reset WHERE account_id=$1',[account.$id]);
  await ctx.em.delete('UserAccount',account.$id);
  await audit(ctx,actor,'ACCOUNT_DELETED',account.$id,{reason,userId:account.userId,role:account.role,wasArchived});
  ctx.after(async()=>{const {publishWrites}=await import('../public/realtime.js');
    await publishWrites([{collection:'UserAccount',type:'delete',doc:account}]);});
  return {accountId:account.$id,userId:account.userId,deleted:true,archived:true,duplicate:false};
}
async function deleteCustomer(ctx,actor,body) {
  manager(actor);
  const rows=await ctx.client.query('SELECT "$id",role FROM app."UserAccount" WHERE "userId"=$1',[field(body.userId,'userId',50,true)]);
  if(rows.rowCount!==1||role(rows.rows[0])!=='customer')fail(404,'CUSTOMER_NOT_FOUND','Customer not found');
  return deleteAccount(ctx,actor,{accountId:rows.rows[0].$id,reason:body.reason||'Customer deleted from staff management'});
}
async function customerAccountId(ctx,body) {
  const rows=await ctx.client.query('SELECT "$id",role FROM app."UserAccount" WHERE "userId"=$1',[field(body.userId,'userId',50,true)]);
  if(rows.rowCount!==1||role(rows.rows[0])!=='customer')fail(404,'CUSTOMER_NOT_FOUND','Customer not found');
  return rows.rows[0].$id;
}
async function banCustomer(ctx,actor,body) {
  return setBan(ctx,actor,{...body,accountId:await customerAccountId(ctx,body),reason:body.reason||'Customer suspension reviewed by staff'});
}
async function resetCustomerPasscode(ctx,actor,body) {
  return resetPasscode(ctx,actor,{...body,accountId:await customerAccountId(ctx,body),
    newPasscodeProof:body.newPasscodeProof||body.passcodeProof,reason:body.reason||'Customer temporary passcode issued by staff'});
}
async function listCustomers(ctx,actor,body) {
  if(!['superadmin','admin','monitor'].includes(role(actor)))fail(403,'STAFF_REQUIRED','Staff permission is required');
  const search=field(body.search,'search',100).toLowerCase(),limit=Number(body.limit||100),offset=Number(body.offset||0);
  if(!Number.isInteger(limit)||limit<1||limit>100||!Number.isInteger(offset)||offset<0||offset>1000000)
    fail(400,'INVALID_PAGINATION','Invalid customer pagination');
  const where=`role='Customer' AND NOT EXISTS(SELECT 1 FROM backend_account_archive a WHERE a.account_id=u."$id")
    AND ($1='' OR lower(coalesce("userId",'')) LIKE $2 OR lower(coalesce(name,'')) LIKE $2 OR phone LIKE $2)`;
  const params=[search,'%'+search.replace(/[\\%_]/g,'\\$&')+'%'];
  const rows=await ctx.client.query(`SELECT "$id" AS "documentId","userId",name,phone,"customerTripBalance" AS "walletBalance","bannedUntil"
    FROM app."UserAccount" u WHERE ${where} ORDER BY "$createdAt","$id" LIMIT $3 OFFSET $4`,[...params,limit,offset]);
  const total=(await ctx.client.query(`SELECT count(*)::int total FROM app."UserAccount" u WHERE ${where}`,params)).rows[0].total;
  return {items:rows.rows.map(r=>({...r,name:r.name||'',walletBalance:Number(r.walletBalance||0),bannedUntil:Number(r.bannedUntil||0)})),total,limit,offset};
}
async function createAccount(ctx,actor,body) {
  // Owner's explicit policy: all customers/drivers self-register. Staff may
  // approve a request, but no alternate direct-account creation path exists.
  fail(410,'SELF_REGISTRATION_REQUIRED','Accounts must be created through self-registration and approval');
}
async function editAccount(ctx,actor,body) {
  const account=await mutableAccount(ctx,body.accountId,body);mayManage(actor,account);
  const updates={};
  if(Object.hasOwn(body,'name'))updates.name=field(body.name,'name',100,true);
  const input=body.profile;
  if(input!=null&&(typeof input!=='object'||Array.isArray(input)))fail(400,'INVALID_ACCOUNT_INPUT','Invalid profile');
  const profile={};
  for(const key of ['licenseNo','carType','carNo','township'])if(Object.hasOwn(input||{},key))profile[key]=field(input[key],key,100);
  if(Object.hasOwn(input||{},'hasCng')){if(typeof input.hasCng!=='boolean')fail(400,'INVALID_ACCOUNT_INPUT','Invalid hasCng');profile.hasCng=input.hasCng;}
  if(Object.keys(profile).length||Object.keys(updates).length) {
    if(Object.keys(updates).length)await ctx.em.update('UserAccount',account.$id,updates);
    const rows=await ctx.client.query('SELECT "$id" FROM app."DriverProfile" WHERE phone=$1 FOR UPDATE',[account.phone]);
    if(rows.rowCount>1)fail(409,'PROFILE_AMBIGUOUS','Duplicate profiles need review');
    if(Object.keys(profile).length&&role(account)==='customer')fail(400,'DRIVER_PROFILE_DENIED','Customer has no driver profile');
    if(rows.rowCount)await ctx.em.update('DriverProfile',rows.rows[0].$id,{...profile,...updates});
    else if(Object.keys(profile).length)await ctx.em.create('DriverProfile','unique()',{phone:account.phone,name:updates.name||account.name||'',licenseNo:'',carType:'',carNo:'',township:'',hasCng:false,
      vehicleClass:account.vehicleClass||'',profilePicBase64:'',profileImageUrl:'',...profile});
  }
  await audit(ctx,actor,'ACCOUNT_ADMIN_EDITED',account.$id,{fields:[...Object.keys(updates),...Object.keys(profile)]});
  return {accountId:account.$id,changed:true};
}
async function resetVehicle(ctx,actor,body) {
  const account=await mutableAccount(ctx,body.accountId,body);mayManage(actor,account);
  if(role(account)!=='driver')fail(400,'DRIVER_ACCOUNT_REQUIRED','Only Driver vehicle class can be reset');
  const reason=field(body.reason,'reason',500,true);await noActiveOrder(ctx,account);
  const rows=await ctx.client.query('SELECT "$id" FROM app."DriverProfile" WHERE phone=$1 FOR UPDATE',[account.phone]);
  if(rows.rowCount>1)fail(409,'PROFILE_AMBIGUOUS','Duplicate profiles need review');
  await ctx.em.update('UserAccount',account.$id,{vehicleClass:''});
  for(const row of rows.rows)await ctx.em.update('DriverProfile',row.$id,{vehicleClass:''});
  if((await ctx.client.query('SELECT 1 FROM app."VehicleClassLockV1" WHERE "$id"=$1',[account.$id])).rowCount)await ctx.em.delete('VehicleClassLockV1',account.$id);
  await ctx.client.query(`INSERT INTO backend_account_vehicle_reset(account_id,reset_by,reason) VALUES($1,$2,$3)
    ON CONFLICT(account_id) DO UPDATE SET reset_by=EXCLUDED.reset_by,reason=EXCLUDED.reason,reset_at=now()`,[account.$id,actor.$id,reason]);
  await revokeSessions(ctx,account);await audit(ctx,actor,'ACCOUNT_ADMIN_VEHICLE_RESET',account.$id,{reason});
  return {accountId:account.$id,vehicleClass:'',promptRequired:true,loginRequired:true};
}
async function vehicleState(ctx,actor,body) {
  // Preserve the original Mingalarpar canonical lock rules; only an explicit audited reset adds a prompt.
  const state=await legacy().profileVehicleState(ctx.api,actor);
  if((await ctx.client.query('SELECT 1 FROM backend_account_vehicle_reset WHERE account_id=$1',[actor.$id])).rowCount)
    return {...state,promptRequired:!state.vehicleClass};
  return state;
}
async function setVehicle(ctx,actor,body) {
  const state=await legacy().profileVehicleSetOnce(ctx.api,actor,body);
  await ctx.client.query('DELETE FROM backend_account_vehicle_reset WHERE account_id=$1',[actor.$id]);return state;
}
async function updateVehicle(ctx,actor,body) {
  const state=await legacy().profileVehicleUpdate(ctx.api,actor,body);
  await ctx.client.query('DELETE FROM backend_account_vehicle_reset WHERE account_id=$1',[actor.$id]);return state;
}
async function manageRole(ctx,actor,body) {
  const rows=await ctx.client.query('SELECT "$id" FROM app."UserAccount" WHERE "userId"=$1',[field(body.targetUserId,'targetUserId',50,true)]);
  if(rows.rowCount!==1)fail(404,'ACCOUNT_NOT_FOUND','Account not found');
  const account=await mutableAccount(ctx,rows.rows[0].$id,body);mayManage(actor,account);
  const selectedRole=field(body.newRole,'newRole',30,true);
  if(role(account)==='customer'||!['Admin','Monitor','Driver'].includes(selectedRole)||(selectedRole==='Admin'&&role(actor)!=='superadmin'))
    fail(403,'ACCOUNT_ROLE_DENIED','This role change is not permitted');
  if(account.role===selectedRole)return {targetUserId:account.userId,role:selectedRole,changed:false};
  await noActiveOrder(ctx,account);
  await ctx.em.update('UserAccount',account.$id,{role:selectedRole});await revokeSessions(ctx,account);
  await audit(ctx,actor,'ACCOUNT_ADMIN_ROLE_CHANGED',account.$id,{from:account.role,to:selectedRole});
  return {targetUserId:account.userId,role:selectedRole,changed:true,loginRequired:true};
}
export const ACCOUNT_HANDLERS={ACCOUNT_ADMIN_CREATE:createAccount,ACCOUNT_ADMIN_EDIT:editAccount,ACCOUNT_ADMIN_RESET_VEHICLE:resetVehicle,MANAGE_USER_ROLE:manageRole,
  PROFILE_VEHICLE_CLASS_STATE:vehicleState,PROFILE_VEHICLE_CLASS_SET_ONCE:setVehicle,PROFILE_VEHICLE_CLASS_UPDATE:updateVehicle,
  CUSTOMER_ADMIN_SET_BAN:banCustomer,CUSTOMER_ADMIN_RESET_PASSWORD:resetCustomerPasscode,
  CUSTOMER_ADMIN_LIST:listCustomers,CUSTOMER_ADMIN_DELETE:deleteCustomer,ACCOUNT_ADMIN_ARCHIVE:deleteAccount,PROFILE_SAVE:saveProfile,REGISTRATION_REVIEW:reviewRegistration,ACCOUNT_PASSCODE_CHANGE:changePasscode,
  ACCOUNT_ADMIN_RESET_PASSWORD:resetPasscode,ACCOUNT_ADMIN_SET_BAN:setBan};
