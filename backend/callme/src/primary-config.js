import {restrictedPrimaryPush,restrictedPushConfig} from './push-transport.js';
export function assertPrimaryConfiguration(env=process.env){
 if(!env.DATABASE_URL)throw new Error('DATABASE_URL is required; there is no reference-database fallback');
 if(env.NODE_ENV==='test')return;
 const db=new URL(env.DATABASE_URL),url=new URL(env.PUBLIC_API_URL||'https://callme.kaitykoko.net');
 if(db.pathname!=='/callme'||url.protocol!=='https:'||url.hostname!=='callme.kaitykoko.net'||!['','/'].includes(url.pathname))throw Error('Call Me requires its one primary database and root API origin');
 if(restrictedPrimaryPush(env))restrictedPushConfig(env);
}
