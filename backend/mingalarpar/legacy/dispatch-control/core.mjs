export const text=v=>v==null?"":String(v);
export function normalizedRole(value){return text(value).trim().toLowerCase().replace(/[ _-]/g,"").replace(/role$/g,"");}
export function parseSetting(key,value){const n=Number(value);if(!Number.isSafeInteger(n))return null;if(key==="distanceWaveSeconds")return n>=1&&n<=30?n:null;if(key==="globalStaffSeconds")return n>=1&&n<=120?n:null;return null;}
export function openGlobalStaffOrder(order){const status=text(order?.status).toLowerCase();return !!order && Number(order.dispatchRevision||0)===1 && text(order.dispatchType).toUpperCase()==="GLOBAL" && text(order.dispatchWave).toUpperCase()==="STAFF" && ["","pending","available","active","new"].includes(status) && order.iceOrder!==true && order.dispatchHasClaim!==true && !text(order.acceptedById).trim() && !text(order.acceptedBy).trim() && !text(order.acceptedByPublicId).trim() && !text(order.acceptedByName).trim();}
export function canEditSettings(role){return ["admin","superadmin"].includes(normalizedRole(role));}
export function canDeclineStaffOffer(role){return ["admin","superadmin","monitor"].includes(normalizedRole(role));}
