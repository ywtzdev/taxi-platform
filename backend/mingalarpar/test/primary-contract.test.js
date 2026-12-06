import test from 'node:test';import assert from 'node:assert/strict';
import {restrictedPushConfig,toRestrictedMessage} from '../src/push-transport.js';
import {geoConfig} from '../src/geo/client.js';
import {createNetwork,sign,verify} from '../src/federation/network.js';
test('primary push pins reject wrong DB/package and bind exact Production app package',()=>{
 for(const [tenant,project,pkg] of [['callme','callmetaxi-578f3','com.christayza.pickuptaxi'],['mingalarpar','mingalarpartaxi-8cfb9','com.chris.mingalarpar']]){
  const env={FEDERATION_TENANT:tenant,DATABASE_URL:'postgres://db/'+tenant,PUSH_DELIVERY_ENABLED:'true',PUSH_TRANSPORT:'restricted-package',PUSH_ANDROID_PACKAGE:pkg,FCM_RELAY_BASE:'http://geo-relay:8094',FIREBASE_SERVICE_ACCOUNT_FILE:'/run/firebase.json'};
  assert.equal(restrictedPushConfig(env).project,project);assert.equal(toRestrictedMessage({token:'fixture',data:{a:'b'}},restrictedPushConfig(env)).android.restricted_package_name,pkg);
  assert.throws(()=>restrictedPushConfig({...env,DATABASE_URL:'postgres://db/other'}));assert.throws(()=>restrictedPushConfig({...env,PUSH_ANDROID_PACKAGE:pkg+'.wrong'}));assert.throws(()=>restrictedPushConfig({...env,PUSH_ANDROID_PACKAGE:tenant==='callme'?'com.christayza.pickuptaxi.test':'com.chris.mingalarpar.vpstest'}));
 }
});
test('primary peer URLs are fixed and obsolete prefixes cannot be contacted',()=>{
 const secret='a'.repeat(64),pool={query:async()=>({rowCount:1})};
 for(const [tenant,peer,host,old] of [['callme','mingalarpar','api.kaitykoko.net','staging'],['mingalarpar','callme','callme.kaitykoko.net','testing']]){
  assert.ok(createNetwork({tenant,peer,pool,secret,url:'https://'+host+'/v1/federation/peer'}));
  assert.throws(()=>createNetwork({tenant,peer,pool,secret,url:'https://'+host+'/'+old+'/v1/federation/peer'}));
 }
});
test('geo only opens the matching company primary database',()=>{
 const old={...process.env};try{
  Object.assign(process.env,{SELF_HOSTED_GEO_ENABLED:'true',GEO_UPSTREAM_BASE:'http://geo-relay:8093',GEO_BACKEND_TOKEN:'b'.repeat(64)});delete process.env.GEO_LOCAL_TEST;
  for(const tenant of ['callme','mingalarpar']){process.env.FEDERATION_TENANT=tenant;process.env.DATABASE_URL='postgres://db/'+tenant;assert.equal(geoConfig().tenant,tenant);process.env.DATABASE_URL='postgres://db/old_secondary';assert.throws(()=>geoConfig());}
 }finally{for(const k of Object.keys(process.env))if(!(k in old))delete process.env[k];Object.assign(process.env,old);}
});

import {mediaReferenceForTest} from '../src/federation/runtime.js';
test('primary root media URLs map to the signed private relay without a double slash',()=>{
 for(const [tenant,host,old] of [['callme','callme.kaitykoko.net','testing'],['mingalarpar','api.kaitykoko.net','staging']]){
  assert.deepEqual(mediaReferenceForTest('https://'+host+'/v1/storage/buckets/pickup_media_bucket/files/fixture/view',tenant),{bucket:'pickup_media_bucket',id:'fixture'});
  assert.equal(mediaReferenceForTest('https://'+host+'/'+old+'/v1/storage/buckets/pickup_media_bucket/files/fixture/view',tenant),null);
  assert.equal(mediaReferenceForTest('https://evil.example/v1/storage/buckets/pickup_media_bucket/files/fixture/view',tenant),null);
 }
});
