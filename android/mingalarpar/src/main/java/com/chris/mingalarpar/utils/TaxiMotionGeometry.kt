package com.chris.mingalarpar.utils

import kotlin.math.*

/** Confirmed-point drawing only. Never feeds distance, fare, presence or dispatch. */
object TaxiMotionGeometry {
    data class Point(val lat: Double, val lng: Double)
    private data class Projection(val point: Point, val index: Int, val along: Double, val offset: Double)
    fun valid(p: Point) = p.lat.isFinite() && p.lng.isFinite() && p.lat in -90.0..90.0 && p.lng in -180.0..180.0
    fun distance(a: Point, b: Point): Double {
        val x = Math.toRadians(b.lng-a.lng) * cos(Math.toRadians((a.lat+b.lat)/2))
        val y = Math.toRadians(b.lat-a.lat)
        return hypot(x,y)*6_371_000.0
    }
    fun angle(from: Float, to: Float): Float = ((to-from+540f)%360f+360f)%360f-180f
    fun degrees(value: Float): Float = ((value%360f)+360f)%360f
    fun bearing(a: Point, b: Point): Float {
        val lat1=Math.toRadians(a.lat); val lat2=Math.toRadians(b.lat); val delta=Math.toRadians(b.lng-a.lng)
        return degrees(Math.toDegrees(atan2(sin(delta)*cos(lat2),cos(lat1)*sin(lat2)-sin(lat1)*cos(lat2)*cos(delta))).toFloat())
    }
    private fun project(p: Point, route: List<Point>): Projection? {
        var best: Projection?=null; var before=0.0
        for(i in 0 until route.lastIndex) {
            val a=route[i]; val b=route[i+1]; val scale=cos(Math.toRadians(p.lat))
            val dx=(b.lng-a.lng)*scale; val dy=b.lat-a.lat; val squared=dx*dx+dy*dy
            val t=if(squared>0) (((p.lng-a.lng)*scale*dx+(p.lat-a.lat)*dy)/squared).coerceIn(0.0,1.0) else 0.0
            val snap=Point(a.lat+(b.lat-a.lat)*t,a.lng+(b.lng-a.lng)*t)
            val offset=distance(p,snap); val length=distance(a,b)
            if(best==null || offset<best.offset) best=Projection(snap,i,before+t*length,offset)
            before+=length
        }
        return best
    }
    /** Only an existing contiguous route, with both fixes close and progress forward. */
    fun roadPath(from: Point, to: Point, route: List<Point>): List<Point>? {
        if(!valid(from)||!valid(to)||route.size !in 2..6000||route.any{!valid(it)}) return null
        val a=project(from,route)?:return null; val b=project(to,route)?:return null
        val length=b.along-a.along
        if(a.offset>25||b.offset>25||length<0||length>max(80.0,distance(from,to)*2.5+30)||length>2500) return null
        return (listOf(from,a.point)+route.subList(a.index+1,b.index+1)+listOf(b.point,to))
            .fold(mutableListOf<Point>()) { out,p -> if(out.isEmpty()||distance(out.last(),p)>0.05) out.add(p); out }
    }
    fun at(path: List<Point>, fraction: Double): Point {
        require(path.isNotEmpty()&&path.all(::valid)&&fraction.isFinite())
        val f=fraction.coerceIn(0.0,1.0)
        if(f==1.0) return path.last()
        val lengths=path.zipWithNext { a,b -> distance(a,b) }; var left=lengths.sum()*f
        for(i in lengths.indices) {
            val length=lengths[i]
            if(left<=length&&length>0) {
                val t=left/length; val a=path[i]; val b=path[i+1]
                return Point(a.lat+(b.lat-a.lat)*t,a.lng+(b.lng-a.lng)*t)
            }
            left-=length
        }
        return path.last()
    }
    const val DEFAULT_MAX_GLIDE_MS = 6_000L
    const val STAFF_TRACKING_MAX_GLIDE_MS = 15_000L
    fun durationMs(gapMs: Long, maxDurationMs: Long = DEFAULT_MAX_GLIDE_MS): Long =
        gapMs.coerceIn(800L, maxDurationMs.coerceAtLeast(800L))
    fun mustSnap(distance: Double, gapMs: Long) = distance>1000.0 || gapMs>180_000L
}
