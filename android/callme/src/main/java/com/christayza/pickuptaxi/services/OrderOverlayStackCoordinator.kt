package com.christayza.pickuptaxi.services

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager

/**
 * Shared vertical stack coordinator for outside-app incoming-order WindowManager overlays.
 * Ensures real orders (IncomingOrderOverlayService) and fake orders (TestOrderOverlayService)
 * always stack strictly one below another without ever overlapping on screen.
 */
internal object OrderOverlayStackCoordinator {
    const val BASE_TOP_DP = 58
    const val GAP_DP = 6
    const val FALLBACK_CARD_HEIGHT_DP = 216

    private data class Slot(
        val key: String,
        val view: View,
        val params: WindowManager.LayoutParams,
        val windowManager: WindowManager,
        val density: Float,
        var lastHeightPx: Int,
        val layoutListener: View.OnLayoutChangeListener
    )

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val overlayGuard = com.taxi.core.services.OverlayWindowManagerGuard()
    private val slots = linkedMapOf<String, Slot>()

    internal fun computeStackedTops(
        baseTopPx: Int,
        gapPx: Int,
        itemHeightsPx: List<Int>
    ): List<Int> {
        if (itemHeightsPx.isEmpty()) return emptyList()
        val tops = ArrayList<Int>(itemHeightsPx.size)
        var cursor = baseTopPx
        for (height in itemHeightsPx) {
            tops.add(cursor)
            cursor += height.coerceAtLeast(1) + gapPx
        }
        return tops
    }

    fun measureHeightPx(view: View, screenWidthPx: Int, fallbackPx: Int): Int =
        runCatching {
            val widthSpec = View.MeasureSpec.makeMeasureSpec(
                screenWidthPx.coerceAtLeast(1),
                View.MeasureSpec.EXACTLY
            )
            val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            view.measure(widthSpec, heightSpec)
            view.measuredHeight.takeIf { it > 0 } ?: fallbackPx
        }.getOrDefault(fallbackPx)

    fun nextTopPx(density: Float, excludeKey: String? = null): Int {
        val baseTopPx = dpToPx(BASE_TOP_DP, density)
        val gapPx = dpToPx(GAP_DP, density)
        val fallbackPx = dpToPx(FALLBACK_CARD_HEIGHT_DP, density)
        val heights = slots.values
            .filter { excludeKey == null || it.key != excludeKey }
            .map { resolveHeightPx(it.view, it.lastHeightPx.takeIf { h -> h > 0 } ?: fallbackPx) }
        var cursor = baseTopPx
        for (h in heights) cursor += h + gapPx
        return cursor
    }

    fun register(
        key: String,
        view: View,
        params: WindowManager.LayoutParams,
        windowManager: WindowManager,
        density: Float,
        measuredHeightPx: Int = 0
    ) {
        unregister(key, relayoutNow = false)
        val fallbackPx = measuredHeightPx.takeIf { it > 0 } ?: dpToPx(FALLBACK_CARD_HEIGHT_DP, density)
        val initialHeight = resolveHeightPx(view, fallbackPx)
        val listener = View.OnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val measured = (bottom - top).takeIf { it > 0 } ?: return@OnLayoutChangeListener
            val current = slots[key] ?: return@OnLayoutChangeListener
            if (current.lastHeightPx != measured) {
                current.lastHeightPx = measured
                mainHandler.post { relayout() }
            }
        }
        overlayGuard.markAdded(view)
        view.addOnLayoutChangeListener(listener)
        slots[key] = Slot(
            key = key,
            view = view,
            params = params,
            windowManager = windowManager,
            density = density,
            lastHeightPx = initialHeight,
            layoutListener = listener
        )
        relayout()
    }

    fun unregister(key: String, relayoutNow: Boolean = true) {
        val removed = slots.remove(key) ?: return
        runCatching { removed.view.removeOnLayoutChangeListener(removed.layoutListener) }
        if (relayoutNow) relayout()
    }

    fun relayout() {
        if (slots.isEmpty()) return
        val firstDensity = slots.values.first().density
        val baseTopPx = dpToPx(BASE_TOP_DP, firstDensity)
        val gapPx = dpToPx(GAP_DP, firstDensity)
        val ordered = slots.values.toList()
        val heights = ordered.map { slot ->
            val fallbackPx = slot.lastHeightPx.takeIf { it > 0 }
                ?: dpToPx(FALLBACK_CARD_HEIGHT_DP, slot.density)
            val height = resolveHeightPx(slot.view, fallbackPx)
            slot.lastHeightPx = height
            height
        }
        val tops = computeStackedTops(baseTopPx, gapPx, heights)
        ordered.forEachIndexed { index, slot ->
            val targetY = tops[index]
            if (slot.params.y != targetY) {
                slot.params.y = targetY
                overlayGuard.updateLayoutIfAttached(slot.windowManager, slot.view, slot.params)
            }
        }
    }

    private fun resolveHeightPx(view: View, fallbackPx: Int): Int {
        val laidOut = view.height
        if (laidOut > 0) return laidOut
        val measured = view.measuredHeight
        if (measured > 0) return measured
        return fallbackPx
    }

    private fun dpToPx(dp: Int, density: Float): Int = (dp * density).toInt()
}
