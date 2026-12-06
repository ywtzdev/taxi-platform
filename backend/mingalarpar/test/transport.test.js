import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {publicApiAllowed} from '../src/api-access.js';
import {tokenFrom} from '../src/public/session.js';
import {importedProof} from '../src/imported-proof.js';
import {recipientPayloads} from '../src/notifications.js';
import {sdkErrorEnvelope} from '../src/public/errors.js';
import {canonicalSettlementBody} from '../src/settlement-policy.js';
const token='a'.repeat(64);
test('only manual settlement canonicalizes the separate Android ride link without mutating input',()=>{
  const fn='callmetaxi-trip-settlement-v1';
  const body={action:'SETTLE_TRIP',trip:{id:'manual:1001:12345',rideOrderId:' order-123 ',isManualTrip:true}};
  assert.deepEqual(canonicalSettlementBody(fn,body),{action:'SETTLE_TRIP',trip:{id:'order-123',rideOrderId:'order-123',isManualTrip:true}});
  assert.equal(body.trip.id,'manual:1001:12345');
  for(const other of [{...body,action:'OTHER'},{...body,trip:{...body.trip,isManualTrip:false}},
    {...body,trip:{...body.trip,rideOrderId:''}},{...body,trip:{...body.trip,rideOrderId:42}}])
    assert.equal(canonicalSettlementBody(fn,other),other);
  assert.equal(canonicalSettlementBody('callmetaxi-v39-business-ops-v1',body),body);
});
test('all SDK REST errors have numeric code, including gate/rate-limit/parser failures',()=>{
  for(const [status,symbol] of [[503,'API_NOT_OPEN'],[503,'UPLOAD_BUSY'],[429,'LOGIN_RATE_LIMITED'],[400,'FST_ERR_CTP_INVALID_JSON_BODY']]) {
    for(const path of ['/v1/databases/d/collections/c/documents','/v1/functions/f/executions','/v1/storage/buckets/b/files']) {
      const original=JSON.stringify({ok:false,code:symbol,message:'Request rejected'});
      const body=JSON.parse(sdkErrorEnvelope(path,status,original));
      assert.equal(typeof body.code,'number');assert.equal(body.code,status);assert.equal(body.type,symbol);
      assert.equal(sdkErrorEnvelope('/v1/fn/f',status,original),original);
      assert.equal(sdkErrorEnvelope(path,201,original),original);
    }
  }
});
test('explicit Android transport never falls back to a stale SDK cookie',()=>{
  assert.equal(tokenFrom({cookie:'callme_session=old','x-mingalar-transport':'explicit'}),'');
  assert.equal(tokenFrom({cookie:'callme_session=old','x-mingalar-transport':'explicit','x-callme-session':'new'}),'new');
  assert.equal(tokenFrom({cookie:'callme_session=legacy'}),'legacy');
});
test('only the primary API maintenance switch opens HTTP and realtime access',async()=>{
 const env={PUBLIC_API_ENABLED:'false'};
 assert.equal(await publicApiAllowed({'x-mingalar-staging':token},{env}),false);
 env.PUBLIC_API_ENABLED='true';assert.equal(await publicApiAllowed({},{env}),true);
});
test('legacy credential normalization preserves the old login contract',()=>{
  assert.equal(importedProof('AB'.repeat(32)),'ab'.repeat(32));
  assert.equal(importedProof('123456'),crypto.createHash('sha256').update('123456').digest('hex'));
  assert.throws(()=>importedProof('unexpected-password'));
});
test('every FCM token payload is bound to its unique current canonical account',async()=>{
  const messages=await recipientPayloads({tokens:['one','two','shared','missing'],data:{action:'SYNC_ORDER'}},async()=>[
    {token:'one',phone:'fixture-phone-one',userId:'fixture-id-one'},
    {token:'two',phone:'fixture-phone-two',userId:'fixture-id-two'},
    {token:'shared',phone:'fixture-phone-three',userId:'fixture-id-three'},
    {token:'shared',phone:'fixture-phone-four',userId:'fixture-id-four'}]);
  assert.equal(messages[0].data.recipientPhone,'fixture-phone-one');assert.equal(messages[1].data.recipientUserId,'fixture-id-two');
  assert.equal(messages[0].token,'one');assert.equal(messages[0].tokens,undefined);assert.equal(messages[2],null);assert.equal(messages[3],null);
  const stale=await recipientPayloads({token:'one',data:{recipientPhone:'previous-owner',recipientUserId:'previous-owner'}},async()=>[{token:'one',phone:'fixture-phone-one',userId:'fixture-id-one'}]);assert.equal(stale[0],null);
});
