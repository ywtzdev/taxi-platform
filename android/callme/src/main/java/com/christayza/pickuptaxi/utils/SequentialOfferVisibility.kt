package com.christayza.pickuptaxi.utils

object SequentialOfferVisibility {
    fun matches(offerWave: String, offeredAt: Long, orderWave: String, orderStartedAt: Long): Boolean =
        offerWave.uppercase() == orderWave.uppercase() && offeredAt > 0L && offeredAt == orderStartedAt
}
