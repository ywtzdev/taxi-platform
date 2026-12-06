package com.christayza.pickuptaxi.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderOverlayStackCoordinatorTest {

    @Test
    fun stackedBannerTopsNeverOverlapRegardlessOfCardHeights() {
        val baseTop = 174 // ~58dp at 3x density
        val gap = 30 // ~10dp at 3x density
        val heights = listOf(480, 540, 460)

        val tops = OrderOverlayStackCoordinator.computeStackedTops(baseTop, gap, heights)

        assertEquals(listOf(174, 684, 1254), tops)
        for (i in 1 until tops.size) {
            val prevBottom = tops[i - 1] + heights[i - 1]
            assertTrue(
                "Overlay banner $i top (${tops[i]}) must be strictly below banner ${i - 1} bottom ($prevBottom)",
                tops[i] >= prevBottom + gap
            )
        }
    }

    @Test
    fun singleBannerStartsAtBaseTopAndEmptyReturnsEmpty() {
        assertEquals(emptyList<Int>(), OrderOverlayStackCoordinator.computeStackedTops(100, 20, emptyList()))
        assertEquals(listOf(100), OrderOverlayStackCoordinator.computeStackedTops(100, 20, listOf(420)))
    }

    @Test
    fun mixedRealAndFakeCardsWithDynamicHeightExpansionNeverOverlap() {
        val density = 3f
        val baseTop = (OrderOverlayStackCoordinator.BASE_TOP_DP * density).toInt()
        val gap = (OrderOverlayStackCoordinator.GAP_DP * density).toInt()
        // Real card (with Dong price + error notice expanded) followed by Fake card followed by Real card
        val heights = listOf(690, 580, 620)

        val tops = OrderOverlayStackCoordinator.computeStackedTops(baseTop, gap, heights)

        assertEquals(3, tops.size)
        assertEquals(baseTop, tops[0])
        assertEquals(baseTop + 690 + gap, tops[1])
        assertEquals(baseTop + 690 + gap + 580 + gap, tops[2])
        for (i in 1 until tops.size) {
            val prevBottom = tops[i - 1] + heights[i - 1]
            assertTrue(tops[i] >= prevBottom + gap)
        }
    }
}
