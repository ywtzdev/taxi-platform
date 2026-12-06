export function customerBookingHasDetails({destination=false,note='',audioUrl='',audioDurationMs=0}={}) {
 return destination===true || (typeof note==='string'&&note.trim().length>0) ||
  (typeof audioUrl==='string'&&audioUrl.trim().length>0&&Number.isFinite(Number(audioDurationMs))&&Number(audioDurationMs)>=350);
}
