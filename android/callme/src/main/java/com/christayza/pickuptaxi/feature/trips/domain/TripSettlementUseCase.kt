package com.christayza.pickuptaxi.feature.trips.domain

import android.content.Context
import com.taxi.core.core.concurrency.AppCoroutineScopes
import com.taxi.core.core.concurrency.KeyedSingleFlight
import com.taxi.core.core.network.OperationExecutor
import com.taxi.core.core.network.OperationPolicies
import com.taxi.core.core.error.toUserMessage
import com.taxi.core.models.TripRecord
import com.christayza.pickuptaxi.repository.TripSettlementProof

interface TripSettlementGateway {
    suspend fun settleTrip(
        context: Context,
        trip: TripRecord,
        proof: TripSettlementProof
    ): Result<String>
}

/**
 * Keeps TripFinisher independent from Appwrite and prevents duplicate Finish taps
 * from creating concurrent settlement requests for the same Trip.
 */
class TripSettlementUseCase(
    private val gateway: TripSettlementGateway,
    private val singleFlight: KeyedSingleFlight = KeyedSingleFlight(AppCoroutineScopes.io),
    private val operations: OperationExecutor = OperationExecutor()
) {
    suspend operator fun invoke(
        context: Context,
        trip: TripRecord,
        proof: TripSettlementProof
    ): Result<String> = singleFlight.run("trip:settlement:${trip.id}") {
        operations.execute(OperationPolicies.Settlement) {
            gateway.settleTrip(context, trip, proof).getOrThrow()
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { error ->
                Result.failure(
                    IllegalStateException(
                        error.toUserMessage("ခရီးစဉ်ငွေစာရင်း မပြီးသေးပါ။ Network ကိုစစ်ပြီး ထပ်နှိပ်ပါ။"),
                        error
                    )
                )
            }
        )
    }
}
