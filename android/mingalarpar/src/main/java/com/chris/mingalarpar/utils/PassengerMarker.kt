package com.chris.mingalarpar.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** Local person icon used by Customer and Driver maps; no remote asset or API. */
fun passengerMarkerBitmap(density: Float): Bitmap {
    val size = (44f * density).toInt().coerceIn(44, 256)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(size / 44f, size / 44f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.WHITE; canvas.drawCircle(22f, 22f, 21f, paint)
    paint.color = Color.rgb(177, 28, 32); canvas.drawCircle(22f, 22f, 18f, paint)
    paint.color = Color.WHITE; canvas.drawCircle(22f, 15f, 5f, paint)
    canvas.drawRoundRect(12f, 22f, 32f, 33f, 7f, 7f, paint)
    return bitmap
}
