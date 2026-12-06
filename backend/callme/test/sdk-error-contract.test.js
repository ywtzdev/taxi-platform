import test from 'node:test';import assert from 'node:assert/strict';import {sdkErrorEnvelope} from '../src/public/errors.js';
test('SDK document/function/auth failures always have numeric error code on HTTP errors',()=>{
 for(const url of ['/v1/functions/x/executions','/v1/databases/x/collections/y/documents','/v1/account/sessions/anonymous'])for(const status of [400,401,403,404,429,500,503]){
  const body=JSON.parse(sdkErrorEnvelope(url,status,JSON.stringify({code:'AUTH_RATE_LIMITED',message:'Retry later'})));assert.equal(body.code,status);assert.equal(typeof body.code,'number');assert.equal(body.type,'AUTH_RATE_LIMITED');
 }
});
test('native business/federation/geo contracts and successful SDK bodies stay unchanged',()=>{
 const body=JSON.stringify({code:'TRANSFER_PROGRESS_DENIED',message:'Denied'});
 for(const url of ['/v1/fn/business','/v1/federation/peer','/v1/geo/v1/config'])assert.equal(sdkErrorEnvelope(url,409,body),body);
 assert.equal(sdkErrorEnvelope('/v1/functions/x/executions',201,body),body);
});
