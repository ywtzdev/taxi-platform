const fail=(status,code,message)=>{throw Object.assign(new Error(message),{status,publicCode:code});};
// Older Android releases sent manual:<driver>:<start> as trip.id and the actual
// server order separately. All financial identities must use that canonical order,
// not a caller-chosen key which could settle the same ride more than once.
export function canonicalSettlementBody(functionId,body) {
  if(functionId!=='callmetaxi-trip-settlement-v1'||body?.action!=='SETTLE_TRIP'||body.trip?.isManualTrip!==true)return body;
  const orderId=typeof body.trip.rideOrderId==='string'?body.trip.rideOrderId.trim():'';
  return orderId?{...body,trip:{...body.trip,id:orderId,rideOrderId:orderId}}:body;
}
export function isVerifiedSettledTrip(trip,driverId) {
  try{
    const audit=JSON.parse(String(trip.extraChargesMap||'{}')).__callmetaxiFareAuditV13;
    const proof=audit?.driverWalletSnapshotV1;
    return audit?.version==='V14_FAST_ATOMIC' && Number(audit.customerTotal)===Number(trip.cost) &&
      proof?.driverId===driverId && proof?.orderId===trip.customId && proof?.tripDocumentId===trip.$id && Number.isSafeInteger(proof.amount);
  }catch{return false;}
}
export async function validateSettlement(api,actor,body) {
  const trip=body.trip||{};
  let order;
  try{order=await api.get('RideOrder',String(trip.id||''));}
  catch(e){if(e.status===404)fail(409,'SETTLEMENT_ORDER_REQUIRED','Create the canonical trip/order before settling it');throw e;}
  if(String(order.acceptedById)!==String(actor.userId) || String(order.acceptedBy)!==String(actor.phone))
    fail(403,'SETTLEMENT_DRIVER_MISMATCH','Order is not assigned to this session');
  if((order.isManualTrip===true)!==(trip.isManualTrip===true))fail(409,'SETTLEMENT_KIND_MISMATCH','Trip kind does not match the order');
  if(!['accepted','assigned','active','started','driving','in_progress','completed'].includes(String(order.status).toLowerCase()))
    fail(409,'SETTLEMENT_STATE_INVALID','Order cannot be settled in its current state');
  if(order.isManualTrip===true) {
    for(const key of ['appCommission','adminOrderCommission','dongPrice'])if(Number(trip[key]||0)!==Number(order[key]||0))
      fail(409,'SETTLEMENT_COMMISSION_MISMATCH','Manual trip prices must match its canonical order');
    if((trip.isDongOrder===true)!==(order.isDongOrder===true))fail(409,'SETTLEMENT_KIND_MISMATCH','Manual fare mode changed');
  }
}
