import {specialPriceAt,SpecialPriceError} from './special-price-policy-v1.js';
const fail=()=>{throw new SpecialPriceError('Authoritative start pricing is missing or invalid','START_PRICING_INVALID',409)};
function money(value){if(typeof value!=='number'||!Number.isSafeInteger(value)||value<0||value>100000000)fail();return value}
export function captureStartPricing(original,settings,type,timeMs){
 const special=specialPriceAt(settings.sessions,type,timeMs,settings.revision);
 return parseStartPricing(JSON.stringify({version:1,type,originalStartFare:money(original.startFare),effectiveStartFare:money(original.startFare+special.amountKs),ratePerKm:money(original.ratePerKm),waitingRatePerMinute:money(original.waitingRatePerMinute),specialAmountKs:special.amountKs,specialSessionId:special.sessionId,specialSettingsRevision:settings.revision,specialAppliedAt:timeMs}));
}
// This accepts only snapshots read from an authoritative order document.
// It does not authenticate client input; callers must never pass client snapshots.
export function parseStartPricing(raw){
 if(typeof raw!=='string'||Buffer.byteLength(raw)>4096)fail();
 let c;try{c=JSON.parse(raw)}catch{fail()}
 if(!c||c.version!==1||!['CUSTOMER','APP','MANUAL'].includes(c.type))fail();
 for(const key of ['originalStartFare','effectiveStartFare','ratePerKm','waitingRatePerMinute','specialAmountKs'])money(c[key]);
 if(c.effectiveStartFare!==c.originalStartFare+c.specialAmountKs)fail();
 for(const key of ['specialSettingsRevision','specialAppliedAt'])if(!Number.isSafeInteger(c[key])||c[key]<0)fail();
 if(typeof c.specialSessionId!=='string'||c.specialSessionId.length>36||c.specialAmountKs>0&&!/^[a-zA-Z0-9_-]{1,36}$/.test(c.specialSessionId))fail();
 return c;
}
export function validateCapturedMeterFare(capture,fare){
 const c=parseStartPricing(JSON.stringify(capture));
 if(fare.startFare!==c.effectiveStartFare||fare.ratePerKm!==c.ratePerKm||fare.waitingRatePerMinute!==c.waitingRatePerMinute)throw new SpecialPriceError('Meter fare differs from authoritative start pricing','START_PRICING_MISMATCH',409);
 return c;
}
