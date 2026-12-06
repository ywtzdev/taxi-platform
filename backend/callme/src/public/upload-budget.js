import fs from 'node:fs/promises';
let pending=0;
export async function reserveUploadBudget(dir,bytes,{capacity=512*1024*1024,minFree=2*1024*1024*1024}={}){
 const fail=()=>{throw Object.assign(new Error('Media storage capacity is unavailable'),{status:507,publicCode:'MEDIA_CAPACITY'});};
 if(!Number.isSafeInteger(bytes)||bytes<=0||pending+bytes>capacity)fail();
 pending+=bytes;let released=false;
 const release=()=>{if(!released){released=true;pending-=bytes;}};
 try{await fs.mkdir(dir,{recursive:true});const disk=await fs.statfs(dir);if(Number(disk.bavail)*Number(disk.bsize)<minFree+pending)fail();return release;}
 catch(e){release();throw e;}
}
