/** Pure amount calculation. Caller must supply server-authorized current pricing. */
const MAX_KS=100_000_000;
function whole(value,name){
 if(!Number.isSafeInteger(value)||value<0||value>MAX_KS)throw new Error(`${name} invalid`);
 return value;
}
export function fixedCustomerFare({distanceMeters,startFare,ratePerKm,adminCommission}){
 if(!Number.isFinite(distanceMeters)||distanceMeters<=0||distanceMeters>2_000_000)throw new Error('distanceMeters invalid');
 const start=whole(startFare,'startFare'),rate=whole(ratePerKm,'ratePerKm'),commission=whole(adminCommission,'adminCommission');
 // ORS meters become millimeters; BigInt avoids floating-point errors at the 50 Ks boundary.
 const mm=BigInt(Math.round(distanceMeters*1000)+(distanceMeters<5000?500_000:1_000_000));
 const scaled=BigInt(start)*1_000_000n+mm*BigInt(rate);
 const hundred=100_000_000n;
 const rounded=(scaled/hundred+(scaled%hundred>50_000_000n?1n:0n))*100n;
 const baseFareKs=Number(rounded),totalFareKs=baseFareKs+commission;
 whole(baseFareKs,'baseFareKs');whole(totalFareKs,'totalFareKs');
 return Object.freeze({baseFareKs,adminCommissionKs:commission,totalFareKs,distanceMeters,startFare:start,ratePerKm:rate});
}
