package com.chris.mingalarpar.remaining
import com.chris.mingalarpar.utils.*
private var count=0
private fun test(name:String, run:()->Unit) { run(); count++; println("PASS $name") }
private fun runRemainingPolicies(){
 val vehicleRoles=listOf("Driver","Customer","Admin","SuperAdmin","Super Admin","Monitor","Creator","UnknownRole")
 for(role in vehicleRoles) test("blank vehicle $role is invalid") { check(VehicleChoicePolicy.forRole(role, "") == null) }
 for(v in listOf("EV","FIELDER","OTHERS")) test("canonical $v"){check(VehicleChoicePolicy.normalize(v)==v)}
 test("Other singular normalizes") {check(VehicleChoicePolicy.normalize(" Other ")=="OTHERS")}
 test("unknown never defaults"){check(VehicleChoicePolicy.normalize("taxi")==null)}
 for(role in vehicleRoles) for(v in listOf("EV","FIELDER","OTHERS")) test("vehicle required $role $v") { check(VehicleChoicePolicy.forRole(role, v) == v) }
 for(role in listOf("Admin","SuperAdmin","Super Admin","Monitor")) test("staff $role"){check(TakenNoticePolicy.allowed(role,"u","p","",""))}
 for(role in listOf("Driver","Customer","Moderator","","Offline")) test("not staff $role"){check(!TakenNoticePolicy.allowed(role,"u","p","other","other"))}
 test("blank identities never match"){check(!TakenNoticePolicy.allowed("Driver","","","",""));check(!TakenNoticePolicy.allowed("Admin","","","", ""))}
 test("creator by id"){check(TakenNoticePolicy.allowed("Driver","c","p","c",""))}
 test("creator by phone"){check(TakenNoticePolicy.allowed("Customer","c","099","","099"))}
 test("V4 creator parsed"){check(TakenNoticePolicy.allowedText("Driver","u","099","ACCEPT_NOTI_V4|App1|w|100|order|099|0|0"))}
 test("V4 bystander rejected"){check(!TakenNoticePolicy.allowedText("Driver","u","101","ACCEPT_NOTI_V4|App1|w|100|order|099"))}
 test("legacy without creator staff only"){check(!TakenNoticePolicy.allowedText("Driver","u","099","ACCEPT_NOTI_V3|App1|w|100"));check(TakenNoticePolicy.allowedText("Admin","a","099","ACCEPT_NOTI_V3|App1|w|100"))}
 test("unrelated message unaffected"){check(TakenNoticePolicy.allowedText("Driver","u","p","hello"))}
 val o="a".repeat(64);val o2="b".repeat(64)
 fun event(id:String,time:Long=1000)=LifecycleSoundOutbox.Event(id,"trip_completed",o,time)
 test("enqueue and stable duplicate") {val q=LifecycleSoundOutbox();check(q.offer(event("a"),1000)==LifecycleSoundOutbox.Offer.ADDED);check(q.offer(event("a"),1001)==LifecycleSoundOutbox.Offer.DUPLICATE);check(q.pending.size==1)}
 test("queued until recording ends") {val q=LifecycleSoundOutbox();q.offer(event("a"),1000);check(q.next(o,1001,recording=true)==null);check(q.pending.size==1);check(q.next(o,1001,false)?.id=="a")}
 test("ack only own exact event") {val q=LifecycleSoundOutbox();q.offer(event("a"),1000);q.ack(o2,"a",1001);check(q.pending.size==1);q.ack(o,"a",1002);check(q.pending.isEmpty());check(q.offer(event("a"),1003)==LifecycleSoundOutbox.Offer.DUPLICATE)}
 test("account isolation") {val q=LifecycleSoundOutbox();q.offer(event("a"),1000);check(q.next(o2,1001,false)==null)}
 test("retry records retained and fair") {val q=LifecycleSoundOutbox();q.offer(event("a"),1000);q.offer(event("b"),1000);q.failed(o,"a",1000);check(q.pending.size==2);check(q.next(o,1001,false)?.id=="b");q.ack(o,"b",1002);check(q.next(o,4000,false)?.id=="a")}
 test("persistence roundtrip retains ack") {val q=LifecycleSoundOutbox();q.offer(event("a"),1000);q.offer(event("b"),1000);q.ack(o,"a",1001);val restored=LifecycleSoundOutbox.restore(q.pending,q.receipts,1002);check(restored.next(o,1003,false)?.id=="b");check(restored.offer(event("a"),1003)==LifecycleSoundOutbox.Offer.DUPLICATE)}
 test("overflow does not evict other event") {val q=LifecycleSoundOutbox(capacity=2);q.offer(event("a"),1000);q.offer(event("b"),1000);check(q.offer(event("c"),1000)==LifecycleSoundOutbox.Offer.FULL);check(q.pending.map{it.id}==listOf("a","b"))}
 test("unknown type refused") {val q=LifecycleSoundOutbox();check(q.offer(event("a").copy(type="money_sound"),1000)==LifecycleSoundOutbox.Offer.INVALID)}
 test("expired event not replayed") {val q=LifecycleSoundOutbox();q.offer(event("a"),1000);check(q.next(o,1000+LifecycleSoundOutbox.TTL_MS,false)==null)}
 test("future malformed timestamps rejected") {val q=LifecycleSoundOutbox();check(q.offer(event("a",1_000_000),1000)==LifecycleSoundOutbox.Offer.INVALID)}
 // Only authenticated assigned-driver events select the two trip MP3s.
 // Unqualified historical queue events retain an ordinary notification, not silence.
 test("legacy mappings retain contact arrival and ordinary trip notices") {check(LifecycleSoundOutbox.soundName("customer_contacting")=="customer");check(LifecycleSoundOutbox.soundName("driver_arrived")=="youkshisountsai");check(LifecycleSoundOutbox.soundName("trip_departed")=="__normal_notification_v140__");check(LifecycleSoundOutbox.soundName("trip_completed")=="__normal_notification_v140__")}
 test("verified driver departure uses original MP3") {check(LifecycleSoundOutbox.soundName("trip_departed_driver_v140")=="satinhtwetkhwar")}
 test("verified driver completion uses original MP3") {check(LifecycleSoundOutbox.soundName("trip_completed_driver_v140")=="end")}
 test("creator departure receives ordinary notification") {check(LifecycleSoundOutbox.soundName("trip_departed_notice_v140")=="__normal_notification_v140__")}
 test("creator completion receives ordinary notification") {check(LifecycleSoundOutbox.soundName("trip_completed_notice_v140")=="__normal_notification_v140__")}
 test("trip routing uses assigned identity not creator identity") {for(type in listOf("trip_departed","trip_completed")){check(TripLifecycleAudioPolicy.forRecipient(type,"driver-id","099","driver-id","099")==type+"_driver_v140");check(TripLifecycleAudioPolicy.forRecipient(type,"creator-id","098","driver-id","099")==type+"_notice_v140")}}
 test("explicit creator notice is never upgraded") {for(type in listOf("trip_departed","trip_completed")){check(TripLifecycleAudioPolicy.forRecipient(type+"_notice_v140","driver-id","099","driver-id","099")==type+"_notice_v140")}}
 test("unknown trip audience is ordinary and low warning unchanged") {for(type in listOf("trip_departed","trip_completed")){check(TripLifecycleAudioPolicy.forRecipient(type,"","","","")==type+"_notice_v140")};check(LifecycleSoundOutbox.soundName("wallet_low_local_v19")=="low")}
 test("explicit creator notice remains a queued event") {for(type in listOf("trip_departed_notice_v140","trip_completed_notice_v140")){val q=LifecycleSoundOutbox();check(q.offer(LifecycleSoundOutbox.Event("notice",type,o,1000),1000)==LifecycleSoundOutbox.Offer.ADDED);check(q.next(o,1001,false)?.type==type)}}
 println("KOTLIN_POLICY_NAMED_TESTS=$count PASS")
}

class RemainingPoliciesTest { @org.junit.Test fun verifiesRequestedContract() { runRemainingPolicies() } }
