// Credential-only verification: never calls the FCM send APIs or prints tokens.
import fs from 'node:fs';
import {cert} from 'firebase-admin/app';
const file=process.env.FIREBASE_SERVICE_ACCOUNT_FILE;
if(!file)throw new Error('Firebase credential file is not configured');
const service=JSON.parse(fs.readFileSync(file,'utf8'));
if(service.type!=='service_account'||!service.private_key||!service.client_email)throw new Error('Invalid service-account JSON');
const timeout=setTimeout(()=>{console.error('Firebase credential verification timed out');process.exit(1);},20000);
try {
  const token=await cert(service).getAccessToken();
  if(!token.access_token||token.expires_in<1)throw new Error('No usable OAuth credential');
  console.log(JSON.stringify({credentialAuthenticated:true,notificationSent:false}));
} catch {
  console.error('Firebase credential authentication failed (no credential details logged)');
  process.exitCode=1;
} finally {clearTimeout(timeout);}
