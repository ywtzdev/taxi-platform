package com.chris.mingalarpar.ui.components.maps

import android.animation.ValueAnimator
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.MarkerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.chris.mingalarpar.utils.TaxiMotionGeometry as G

data class VerifiedTaxiVisual(val marker: MarkerState, val bearing: Float)

/** Call Me visual reference only: no extrapolation, and no writes to business GPS. */
@Composable
fun rememberVerifiedTaxiMotion(
    key: String, target: LatLng, reportedBearing: Float?=null, fixAt: Long=0L,
    route: List<LatLng> = emptyList(),
    maxDurationMs: Long = G.DEFAULT_MAX_GLIDE_MS
): VerifiedTaxiVisual {
    val context=LocalContext.current
    val marker=remember(key){MarkerState(position=target)}
    var heading by remember(key){mutableStateOf(G.degrees(reportedBearing?.takeIf{it.isFinite()}?:0f))}
    val history=remember(key){longArrayOf(0L,0L)}
    val latestRoute by rememberUpdatedState(route)
    val latestMaxDurationMs by rememberUpdatedState(maxDurationMs)
    LaunchedEffect(key,target.latitude,target.longitude,fixAt) {
        if(fixAt>0&&history[0]>0&&fixAt<history[0])return@LaunchedEffect
        val receive=SystemClock.elapsedRealtime()
        val gap=if(fixAt>history[0]&&history[0]>0)fixAt-history[0] else if(history[1]>0)receive-history[1] else 0L
        history[0]=maxOf(history[0],fixAt); history[1]=receive
        val start=G.Point(marker.position.latitude,marker.position.longitude)
        val end=G.Point(target.latitude,target.longitude)
        if(!G.valid(end))return@LaunchedEffect
        val distance=G.distance(start,end)
        if(distance<3.0)return@LaunchedEffect
        val animationsEnabled=if(Build.VERSION.SDK_INT>=26)ValueAnimator.areAnimatorsEnabled()
            else Settings.Global.getFloat(context.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0f
        if(!animationsEnabled||G.mustSnap(distance,gap)) {marker.position=target;return@LaunchedEffect}
        // Never join Mingalarpar's recorded GPS-gap segments or invent a road.
        val routeSnapshot = latestRoute
        val path = withContext(Dispatchers.Default) {
            G.roadPath(start, end, routeSnapshot.map { G.Point(it.latitude, it.longitude) })
        } ?: listOf(start, end)
        val duration=G.durationMs(gap,latestMaxDurationMs)*1_000_000L
        val started=withFrameNanos{it}; var last=start; var lastDraw=0L
        while(true) {
            val now=withFrameNanos{it}
            val fraction=((now-started).toDouble()/duration).coerceIn(0.0,1.0)
            if(fraction<1.0&&now-lastDraw<33_000_000L)continue
            lastDraw=now
            val point=G.at(path,fraction)
            if(G.distance(last,point)>0.10)heading=G.degrees(heading+G.angle(heading,G.bearing(last,point))*0.25f)
            marker.position=LatLng(point.lat,point.lng); last=point
            if(fraction>=1.0)break
        }
        marker.position=target
    }
    return VerifiedTaxiVisual(marker,heading)
}
