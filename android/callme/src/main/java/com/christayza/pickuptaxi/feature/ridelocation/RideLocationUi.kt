package com.christayza.pickuptaxi.feature.ridelocation

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.taxi.core.models.RideOrder
import com.taxi.core.models.ChatMessage
import com.christayza.pickuptaxi.utils.SessionEventGate
import com.google.android.gms.maps.model.*
import com.google.maps.android.compose.Marker
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

@Composable
fun CustomerPickupSharingEffect(order: RideOrder?,rideStage: String) {
    val context=LocalContext.current;val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val visible=com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch)
    val active=order?.takeIf{it.customerPortalOrder&&!it.iceOrder&&!it.distanceOver100m&&it.status.lowercase() !in setOf("completed","complete","cancelled","canceled","frozen","expired","deleted","archived","in_progress","started","driving")&&rideStage!="departed"}
    var permissionRevision by remember{mutableIntStateOf(0)}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){permissionRevision++}
    LaunchedEffect(active?.id,active?.acceptedById,active?.status,epoch,visible,permissionRevision) {
        if(!visible)return@LaunchedEffect
        if(active==null){CustomerPickupLocationService.stop(context);return@LaunchedEffect}
        val granted=ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED||ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
        if(granted) {
            while (isActive) {
                CustomerPickupLocationService.start(context,active.id)
                delay(15000L)
            }
        }
        else {
            val prefs=context.getSharedPreferences("callme_pickup_permission_v1",android.content.Context.MODE_PRIVATE)
            if(prefs.getString(active.id,"")!=epoch){prefs.edit().putString(active.id,epoch).apply();launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION))}
        }
    }
}

@Composable
fun CustomerPickupMarker(order: RideOrder?,onPosition: (LatLng?) -> Unit = {}) {
    val epoch by SessionEventGate.sessionEpoch.collectAsState()
    val visible=com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch)
    var point by remember(order?.id,epoch){mutableStateOf<LatLng?>(null)}
    var fixAt by remember(order?.id,epoch){mutableStateOf(0L)}
    LaunchedEffect(order?.id,epoch,visible) {
        if(!visible||order?.customerPortalOrder!=true)return@LaunchedEffect
        while(true) {
            try {
                val response=V39BusinessApi.call("DRIVER_CUSTOMER_LOCATION_GET",JSONObject().put("orderId",order.id),expectedSessionEpoch=epoch)
                check(response.optString("orderId")==order.id)
                val p=response.optJSONObject("point")
                val lat=p?.optDouble("lat",Double.NaN)?:Double.NaN;val lng=p?.optDouble("lng",Double.NaN)?:Double.NaN
                val at=p?.optLong("fixAt",0L)?:0L
                if(p!=null&&CustomerPickupMarkerPolicy.confirmedPoint(response.optString("state"),lat,lng,at)) {
                    if(at>=fixAt){point=LatLng(lat,lng);fixAt=at}
                }else point=null
                if(response.optString("state")=="CLOSED")break
            }catch(cancel: CancellationException){throw cancel}catch(_:Exception){point=null}
            delay(5000L)
        }
    }
    val latestPositionCallback by rememberUpdatedState(onPosition)
    LaunchedEffect(order?.id,point){latestPositionCallback(point)}
    val position=point?:return
    val markerDensity=androidx.compose.ui.platform.LocalDensity.current.density
    val markerContext=androidx.compose.ui.platform.LocalContext.current
    // A small "waving for a taxi" figure (40 dp) instead of the drawn person.
    val icon=remember(markerDensity) {
        val size=(40*markerDensity).toInt().coerceAtLeast(40)
        val source=android.graphics.BitmapFactory.decodeResource(markerContext.resources,com.christayza.pickuptaxi.R.drawable.ic_customer_hail)
        BitmapDescriptorFactory.fromBitmap(Bitmap.createScaledBitmap(source,size,size,true))
    }
    val motion=com.christayza.pickuptaxi.ui.components.maps.rememberVerifiedTaxiMotion("customer-pickup-${order?.id}",position,fixAt=fixAt)
    Marker(state=motion.marker,icon=icon,title="Customer လက်ရှိနေရာ",anchor=androidx.compose.ui.geometry.Offset(0.5f,1f))
}

data class DriverLocationChatUi(val messages: List<ChatMessage>,val creator: Boolean,val busy: Boolean,val seconds: Int,val ready: Boolean,val error: String,val request: () -> Unit)

@Composable
fun rememberDriverLocationChat(order: RideOrder?,currentUserId: String,currentPhone: String,closed: Boolean): DriverLocationChatUi {
    val epoch by SessionEventGate.sessionEpoch.collectAsState();val visible=com.christayza.pickuptaxi.utils.visiblePollingAllowed(epoch);val scope=com.taxi.core.core.concurrency.rememberGuardedCoroutineScope()
    val regular=order!=null&&!order.customerPortalOrder&&order.acceptedById.isNotBlank()
    val creator=regular&&order?.creatorId?.trim()==currentUserId.trim()&&order?.createdBy?.trim()==currentPhone.trim()
    var messages by remember(order?.id,epoch){mutableStateOf<List<ChatMessage>>(emptyList())}
    var busy by remember(order?.id,epoch){mutableStateOf(false)};var ready by remember(order?.id,epoch){mutableStateOf(false)}
    var unlock by remember(order?.id,epoch){mutableStateOf(0L)};var seconds by remember(order?.id,epoch){mutableIntStateOf(0)}
    var error by remember(order?.id,epoch){mutableStateOf("")};var pending by remember(order?.id,epoch){mutableStateOf(false)}
    fun apply(response: JSONObject) {
        check(response.optString("orderId")==order?.id)
        unlock=maxOf(unlock,SystemClock.elapsedRealtime()+(response.optLong("nextAllowedAt")-response.optLong("serverNow")).coerceAtLeast(0L))
        val rows=response.getJSONArray("messages")
        messages=(0 until rows.length()).map{index->val r=rows.getJSONObject(index);val url=r.getString("url");check(url.startsWith("https://maps.google.com/?q="));ChatMessage(id=r.getString("id"),senderId="system",senderRole="System",type="driver_location",timestamp=r.getLong("timestamp"),text="Driver လက်ရှိတည်နေရာ\n$url")}
        ready=true;pending=response.optString("state")=="PENDING"
        error=when(response.optString("state")){"UNAVAILABLE"->"Driver GPS အသစ် မရသေးပါ။ တစ်မိနစ်ပြည့်မှ ပြန်တောင်းပါ။";"WAITING"->"Driver မချိတ်ရသေးပါ";"CLOSED"->"ခရီးစဉ်ပိတ်ထားပါသည်";else->""}
    }
    LaunchedEffect(order?.id,epoch,visible) {
        if(!regular||!visible)return@LaunchedEffect
        repeat(3){attempt->
            try{apply(V39BusinessApi.call("PRIVATE_DRIVER_LOCATION_STATE",JSONObject().put("orderId",order!!.id),expectedSessionEpoch=epoch));return@LaunchedEffect}
            catch(cancel: CancellationException){throw cancel}catch(_:Exception){error="တည်နေရာခလုတ် ပြန်စစ်မရသေးပါ";ready=false}
            if(attempt<2)delay(1500L)
        }
    }
    LaunchedEffect(unlock,visible) {
        if(!visible)return@LaunchedEffect
        do{seconds=((unlock-SystemClock.elapsedRealtime()+999L).coerceAtLeast(0L)/1000L).toInt();if(seconds>0)delay(1000L)}while(seconds>0)
    }
    LaunchedEffect(pending,visible,epoch) {
        if(!pending||!visible||order==null)return@LaunchedEffect
        repeat(8){delay(2000L);try{apply(V39BusinessApi.call("PRIVATE_DRIVER_LOCATION_STATE",JSONObject().put("orderId",order.id),expectedSessionEpoch=epoch));if(!pending)return@LaunchedEffect}catch(cancel: CancellationException){throw cancel}catch(_:Exception){}}
    }
    return DriverLocationChatUi(messages,creator&&!closed,busy||pending,seconds,ready,error){
        if(creator&&!closed&&ready&&!busy&&SystemClock.elapsedRealtime()>=unlock&&order!=null){
            busy=true;unlock=SystemClock.elapsedRealtime()+60000L;error=""
            scope.launch {
                try{apply(V39BusinessApi.call("CREATOR_DRIVER_LOCATION_REQUEST",JSONObject().put("orderId",order.id).put("operationKey","loc:"+UUID.randomUUID()),expectedSessionEpoch=epoch))}
                catch(cancel: CancellationException){throw cancel}catch(_:Exception){error="GPS အသစ် မရသေးပါ။ ပြန်စစ်နေပါသည်။";try{apply(V39BusinessApi.call("PRIVATE_DRIVER_LOCATION_STATE",JSONObject().put("orderId",order.id),expectedSessionEpoch=epoch))}catch(cancel: CancellationException){throw cancel}catch(_:Exception){}}
                finally{if(SessionEventGate.isCurrent(epoch))busy=false}
            }
        }
    }
}
@Composable
fun DriverLocationRequestButton(state: DriverLocationChatUi){
    if(!state.creator)return
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp)){
        OutlinedButton(onClick=state.request,enabled=state.ready&&!state.busy&&state.seconds==0,modifier=Modifier.fillMaxWidth()){
            Text(if(state.busy)"Driver GPS အသစ် စောင့်နေသည်…" else if(state.seconds>0)"${state.seconds} စက္ကန့် စောင့်ပါ" else "Driver တည်နေရာတောင်းရန်")
        }
        if(state.error.isNotBlank())Text(state.error,style=MaterialTheme.typography.bodySmall)
    }
}
