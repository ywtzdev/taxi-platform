// CALLMETAXI_REPORTS_NO_APK_ROOTFIX_V1
// Financial authority remains the unchanged persisted fare audit.
const fields=['appCommission','adminOrderCommission','serviceFee','domeFee','isAdminOrder'];
const auditKey='__callmetaxiFareAuditV13';
const backupKey='__callmetaxiReportCompatV1';
const money=v=>{if(!Number.isSafeInteger(v)||v<0||v>100000000)throw new Error('Invalid financial report evidence');return v;};
const n=v=>money(v??0);
function receiptCommission(r,a){
 if(a.customerPortalOrder===true||r.isManualTrip===true||r.isAdminOrder===true)return n(r.adminOrderCommission);
 return n(r.customServiceFee)>0?n(r.customServiceFee):Math.max(0,n(r.serviceFee)-500);
}
function oldReportDeduction(r){
 if(r.isManualTrip===true)return n(r.appCommission)+n(r.adminOrderCommission);
 if(r.isDongOrder===true)return n(r.appCommission)+n(r.domeFee)+(r.isAdminOrder===true?n(r.adminOrderCommission):n(r.serviceFee));
 return n(r.appCommission)+(r.isAdminOrder===true?n(r.adminOrderCommission):n(r.serviceFee));
}
export function projectTripForLegacyReport(row,audit){
 const app=money(audit.financialAppCommissionDebit),creator=money(audit.creatorWalletDeduction),total=money(audit.totalDriverWalletDeduction);
 if(app+creator!==total)throw new Error('Financial audit deduction is inconsistent');
 const data={...row,appCommission:app};
 if(audit.customerPortalOrder===true)data.isAdminOrder=true;
 if(data.isManualTrip===true||data.isAdminOrder===true)data.adminOrderCommission=creator;
 else data.serviceFee=creator;
 if(data.isManualTrip!==true&&data.isDongOrder===true)data.domeFee=0;
 if(receiptCommission(data,audit)!==receiptCommission(row,audit)||oldReportDeduction(data)!==total){
  return {compatible:false,data:{...row},reason:'OLD_APP_CANNOT_REPRESENT_RECEIPT_AND_DEDUCTION'};
 }
 const changed=fields.some(k=>data[k]!==row[k]);
 if(changed){
  const extra=JSON.parse(row.extraChargesMap||'{}');
  if(!extra||typeof extra!=='object'||Array.isArray(extra))throw new Error('Invalid trip extra charge object');
  if(!extra[backupKey])extra[backupKey]={version:1,original:Object.fromEntries(fields.map(k=>[k,row[k]??(k==='isAdminOrder'?false:0)]))};
  // Keep the financial audit byte content/values intact; never replace the authority with projected values.
  if(extra[auditKey]&&JSON.stringify(extra[auditKey])!==JSON.stringify(audit))throw new Error('Stored financial audit mismatch');
  const encoded=JSON.stringify(extra);
  if(Buffer.byteLength(encoded,'utf8')>90000)return {compatible:false,data:{...row},reason:'EXTRA_PAYLOAD_CAPACITY'};
  data.extraChargesMap=encoded;
 }
 return {compatible:true,data,reason:'RECEIPT_AND_DEDUCTION_PRESERVED'};
}
