/** SDK 5.0.0 casts JSON error.code to Number on its OkHttp thread (outside coroutine catch).
 * Native /fn responses keep their symbolic business codes; REST SDK envelopes use numeric HTTP codes.
 */
export function sdkErrorEnvelope(url,status,payload) {
  if(status<400||!/^\/v1\/(?:databases|storage|functions|account|realtime|locale|avatars|teams|users)(?:[/?]|$)/.test(url))return payload;
  let body;
  try {body=typeof payload==='string'||Buffer.isBuffer(payload)?JSON.parse(String(payload)):payload;} catch {return payload;}
  if(!body||typeof body!=='object'||Array.isArray(body))return payload;
  const type=typeof body.type==='string'?body.type:typeof body.code==='string'?body.code:'general_unknown';
  return JSON.stringify({...body,message:typeof body.message==='string'?body.message:`Request failed (HTTP ${status})`,code:status,type});
}
