import crypto from 'node:crypto';
async function snapshot(ctx,actor){
 if(!actor?.userId)throw Object.assign(new Error('Authentication required'),{status:401,publicCode:'SESSION_REQUIRED'});
 // One SQL statement is one consistent snapshot; never silently truncate 500.
 const rows=(await ctx.client.query('SELECT to_jsonb(s) AS data FROM app."SavedLocation" s WHERE enabled=true ORDER BY name,"$id" LIMIT 10001')).rows;
 if(rows.length>10000)throw Object.assign(new Error('Saved snapshot is too large; contact Admin'),{status:503,publicCode:'SAVED_SNAPSHOT_TOO_LARGE'});
 const locations=rows.map(({data:r})=>({id:r.$id,name:r.name,latitude:Number(r.latitude),longitude:Number(r.longitude),mapLink:r.mapLink||'',featured:r.featured===true}));
 return {locations,complete:true,count:locations.length,version:crypto.createHash('sha256').update(JSON.stringify(locations)).digest('hex')};
}
export const SAVED_SNAPSHOT_HANDLERS={SAVED_LOCATION_SNAPSHOT:snapshot};
