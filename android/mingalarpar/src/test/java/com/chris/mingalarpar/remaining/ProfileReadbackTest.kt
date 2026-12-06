package com.chris.mingalarpar.remaining
import com.chris.mingalarpar.utils.ProfileSaveWorkflow as W
import kotlin.coroutines.*
private fun <T> runSuspend(block:suspend ()->T):T{var r:Result<T>?=null;block.startCoroutine(object:Continuation<T>{override val context=EmptyCoroutineContext;override fun resumeWith(result:Result<T>){r=result}});return r!!.getOrThrow()}
private class Store:W.Store {
 var accounts= listOf(W.Row("u",mapOf("phone" to "09","role" to "Driver","name" to "old","balance" to 34567)))
 var profiles=listOf(W.Row("p",mapOf("phone" to "09","vehicleClass" to "FIELDER")))
 val writes=mutableListOf<Pair<String,Map<String,Any>>>();var failAccount=false;var wrongReadback=false
 override suspend fun accounts(phone:String)=accounts
 override suspend fun profiles(phone:String)=profiles
 override fun newProfileId()="newp"
 override suspend fun writeProfile(id:String,new:Boolean,data:Map<String,Any>){writes+="profile" to data;profiles=listOf(W.Row(id,data))}
 override suspend fun writeAccount(id:String,data:Map<String,Any>){if(failAccount)error("network");writes+="account" to data;accounts=listOf(W.Row(id,accounts.single().data+data))}
 override suspend fun readProfile(id:String)=profiles.single().let {if(wrongReadback)it.copy(data=it.data+mapOf("vehicleClass" to "EV")) else it}
 override suspend fun readAccount(id:String)=accounts.single()
}
private fun runProfileReadback(){
 var n=0
 fun test(name:String,b:()->Unit){b();n++;println("PASS $name")}
 fun draft(vehicle:String="OTHERS")=W.Draft("09","new","lic","car","1","city",false,"",vehicle)
 test("explicit others saved to both rows narrow fields") {val s=Store();runSuspend{W.save(s,draft(),true)};check(s.writes[0].second["vehicleClass"]=="OTHERS");check(s.writes[1].second==mapOf("name" to "new","vehicleClass" to "OTHERS"));check(s.accounts.single().data["balance"]==34567)}
 test("blank selection rejected before any API write") {val s=Store();check(runCatching{runSuspend{W.save(s,draft(""),true)}}.isFailure);check(s.writes.isEmpty())}
 test("invalid selection no write") {val s=Store();check(runCatching{runSuspend{W.save(s,draft("taxi"),true)}}.isFailure);check(s.writes.isEmpty())}
 test("duplicate accounts no mutation") {val s=Store();s.accounts=s.accounts+s.accounts;check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure);check(s.writes.isEmpty())}
 test("missing account no mutation") {val s=Store();s.accounts=emptyList();check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure);check(s.writes.isEmpty())}
 test("duplicate profile no mutation") {val s=Store();s.profiles=s.profiles+s.profiles;check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure);check(s.writes.isEmpty())}
 test("non driver cannot use driver selection flow") {val s=Store();s.accounts=s.accounts.map{it.copy(data=it.data+mapOf("role" to "Admin"))};check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure);check(s.writes.isEmpty())}
 test("account identity mismatch no mutation") {val s=Store();s.accounts=s.accounts.map{it.copy(data=it.data+mapOf("phone" to "other"))};check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure);check(s.writes.isEmpty())}
 test("lost account write no false success or wallet rollback") {val s=Store();s.failAccount=true;check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure);check(s.writes.size==1);check(s.accounts.single().data["balance"]==34567)}
 test("mismatched readback fails") {val s=Store();s.wrongReadback=true;check(runCatching{runSuspend{W.save(s,draft(),true)}}.isFailure)}
 test("new profile uses explicit unique identifier") {val s=Store();s.profiles=emptyList();runSuspend{W.save(s,draft(),true)};check(s.profiles.single().id=="newp")}
 test("non driver profile leaves account vehicle field alone") {val s=Store();runSuspend{W.save(s,draft(""),false)};check(s.writes.last().second.keys==setOf("name"))}
 println("PROFILE_WORKFLOW_NAMED_TESTS=$n PASS; controlled store, no live API")
}

class ProfileReadbackTest { @org.junit.Test fun verifiesRequestedContract() { runProfileReadback() } }
