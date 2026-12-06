package com.chris.mingalarpar.ui.components.maps

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.location.*

/** One-second on-screen drawing feed only. Never changes meter/dispatch GPS or network rates. */
@Composable
fun rememberMapLiveLocation(): Location? {
    val context=LocalContext.current
    val owner=LocalLifecycleOwner.current
    var live by remember{mutableStateOf<Location?>(null)}
    DisposableEffect(context,owner) {
        val client=LocationServices.getFusedLocationProviderClient(context)
        var active=false
        var newest=0L
        val callback=object:LocationCallback() {
            override fun onLocationResult(result:LocationResult) {
                if(!active)return
                val fix=result.lastLocation?:return
                val age=SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos
                if(fix.elapsedRealtimeNanos<=newest||age !in 0..10_000_000_000L)return
                if(!fix.latitude.isFinite()||!fix.longitude.isFinite()||fix.latitude !in -90.0..90.0||
                    fix.longitude !in -180.0..180.0||(fix.latitude==0.0&&fix.longitude==0.0))return
                if(!fix.hasAccuracy()||!fix.accuracy.isFinite()||fix.accuracy>60f)return
                newest=fix.elapsedRealtimeNanos; live=Location(fix)
            }
        }
        fun stop() {active=false; client.removeLocationUpdates(callback); live=null}
        fun start() {
            if(active||ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)return
            active=true
            val request=LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY,1_000L)
                .setMinUpdateIntervalMillis(500L).setMinUpdateDistanceMeters(0f).build()
            runCatching {
                @Suppress("MissingPermission")
                client.requestLocationUpdates(request,callback,Looper.getMainLooper()).addOnFailureListener{active=false}
            }.onFailure{active=false}
        }
        val observer=LifecycleEventObserver{_,event->
            when(event) {Lifecycle.Event.ON_START,Lifecycle.Event.ON_RESUME->start();Lifecycle.Event.ON_STOP->stop();else->Unit}
        }
        owner.lifecycle.addObserver(observer)
        if(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))start()
        onDispose{owner.lifecycle.removeObserver(observer);stop()}
    }
    return live
}
