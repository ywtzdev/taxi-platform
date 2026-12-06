// One public-coordinate route probe; no customer locations or key values are logged.
const key=process.env.CALLMETAXI_ORS_API_KEY;
if(!key)throw new Error('ORS credential is not provisioned');
const r=await fetch('https://api.heigit.org/openrouteservice/v2/directions/driving-car/geojson',{
  method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),
  headers:{'Content-Type':'application/json',Authorization:key},
  body:JSON.stringify({coordinates:[[96.159,16.779],[96.161,16.782]],preference:'shortest',instructions:false,elevation:false})
});
const data=await r.json().catch(()=>({}));
const summary=data.features?.[0]?.properties?.summary;
console.log(JSON.stringify({provider:'openrouteservice',status:r.status,routeValid:!!summary,
  distanceM:summary?.distance,durationS:summary?.duration}));
if(!r.ok||!summary)process.exitCode=1;
