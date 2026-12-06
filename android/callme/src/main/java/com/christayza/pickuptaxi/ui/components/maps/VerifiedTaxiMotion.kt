package com.christayza.pickuptaxi.ui.components.maps

import androidx.compose.runtime.*
import android.os.SystemClock
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.MarkerState
import com.christayza.pickuptaxi.utils.TaxiMotionGeometry as G

private const val JITTER_METERS=3.0
private const val FRAME_NANOS=33_000_000L

internal data class VerifiedTaxiVisual(val marker: MarkerState,val bearing: Float)

/**
 * Grab/Uber-style smooth car: glides from the shown position to each confirmed fix at constant speed, taking as
 * long as the gap between fixes so the car keeps moving instead of jumping and waiting (about one fix behind,
 * never ahead of the truth). No dead reckoning past corners or invented positions; GPS jitter of a parked car
 * (a few metres) neither moves nor turns it.
 */
@Composable
internal fun rememberVerifiedTaxiMotion(
    key: String,target: LatLng,reportedBearing: Float?=null,fixAt: Long=0L,
    route: List<LatLng> = emptyList(),
    maxDurationMs: Long = G.DEFAULT_MAX_GLIDE_MS
): VerifiedTaxiVisual {
    val marker=remember(key){MarkerState(position=target)}
    var heading by remember(key){mutableStateOf(G.degrees(reportedBearing?.takeIf{it.isFinite()}?:0f))}
    var previousFix by remember(key){mutableStateOf(0L)}
    var previousReceive by remember(key){mutableStateOf(0L)}
    var previousRoute by remember(key){mutableStateOf<List<G.Point>>(emptyList())}
    val latestRoute by rememberUpdatedState(route)
    val latestMaxDurationMs by rememberUpdatedState(maxDurationMs)
    LaunchedEffect(key,target.latitude,target.longitude,fixAt) {
        if(fixAt>0&&previousFix>0&&fixAt<previousFix)return@LaunchedEffect
        val currentReceive=SystemClock.elapsedRealtime()
        val gap=if(fixAt>previousFix&&previousFix>0)fixAt-previousFix else if(previousReceive>0)currentReceive-previousReceive else 0L
        previousFix=maxOf(previousFix,fixAt);previousReceive=currentReceive
        val start=G.Point(marker.position.latitude,marker.position.longitude);val end=G.Point(target.latitude,target.longitude)
        if(!G.valid(end))return@LaunchedEffect
        val currentRoute=latestRoute.map{G.Point(it.latitude,it.longitude)}
        val path=G.roadPath(start,end,currentRoute)?:G.roadPath(start,end,previousRoute)?:listOf(start,end)
        previousRoute=currentRoute
        val distance=G.distance(start,end)
        if(distance<JITTER_METERS)return@LaunchedEffect
        // Reconnect/large corrections are positioned honestly, never animated as a journey.
        if(G.mustSnap(distance,gap)) {marker.position=target;return@LaunchedEffect}
        val duration=G.durationMs(gap,latestMaxDurationMs)*1_000_000L
        val started=withFrameNanos{it};var last=start;var lastDraw=0L
        while(true) {
            val now=withFrameNanos{it};val fraction=((now-started).toDouble()/duration).coerceIn(0.0,1.0)
            // ~30 position updates a second are smooth to the eye; every frame (60-120 Hz) for many taxis on the
            // staff map made the map work hard and the whole app feel laggy.
            if(fraction<1.0&&now-lastDraw<FRAME_NANOS)continue
            lastDraw=now
            val point=G.at(path,fraction)
            if(G.distance(last,point)>0.10) {
                val targetHeading=G.bearing(last,point)
                heading=G.degrees(heading+G.angle(heading,targetHeading)*0.25f)
            }
            marker.position=LatLng(point.lat,point.lng);last=point
            if(fraction>=1.0)break
        }
        marker.position=target
    }
    return VerifiedTaxiVisual(marker,heading)
}
