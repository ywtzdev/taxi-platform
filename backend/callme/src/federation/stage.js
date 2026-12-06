// Monotonic presentation metadata. The federation assignment/settlement state machine is unchanged.
const rank={approaching:0,arrived:1,started:2,departed:3};
export function nextRideStage(previous,requested,status){
 let current=Object.hasOwn(rank,previous)?previous:'';
 if(requested&& !Object.hasOwn(rank,requested))throw Object.assign(new Error('Invalid ride stage'),{status:400,publicCode:'TRANSFER_STAGE_INVALID'});
 if(requested&&(!current||rank[requested]>=rank[current]))current=requested;
 if(status==='in_progress'&&(!current||rank[current]<rank.started))current='started';
 return current;
}
export const rideStageOf=row=>nextRideStage(row.order_data?._rideStage||'','',row.state);
