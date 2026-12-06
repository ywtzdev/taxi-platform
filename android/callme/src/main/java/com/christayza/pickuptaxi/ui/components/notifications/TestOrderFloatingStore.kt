package com.christayza.pickuptaxi.ui.components.notifications

import com.christayza.pickuptaxi.utils.SessionEventGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Presentation only. These items NEVER enter RideOrder, dispatch, wallet or real acceptance. */
data class TestOrderFloatingItem(
    val eventId: String,
    val displayId: String,
    val creatorUserId: String,
    val receivedAt: Long,
    val expiresAt: Long,
    // Presentation only; never a RideOrder.
    val creatorName: String = "",
    val locationLink: String = "",
    val audioUrl: String = "",
    // CALLMETAXI_FAKE_ORDER_REALISM_V2: creator-typed pickup name (blank = unknown place, like real).
    val pickupAddress: String = "",
    val playing: Boolean = false,
    val accepting: Boolean = false,
    val acceptUnlockElapsedMs: Long? = null,
    val acceptedUserId: String = "",
    val accepted: Boolean = false,
    val dismissed: Boolean = false
)

data class TestOrderFloatingSnapshot(
    val epoch: String = "",
    val phone: String = "",
    val items: List<TestOrderFloatingItem> = emptyList()
) {
    fun visibleFor(epoch: String, phone: String, now: Long): List<TestOrderFloatingItem> =
        if (epoch.isBlank() || this.epoch != epoch || this.phone != phone) emptyList()
        else items.filter { !it.dismissed && it.expiresAt > now }.sortedBy { it.receivedAt }
}

/** CALLME_FAKE_FLOATING_SESSION_STORE_V1. Memory-only, immutable snapshots; no polling or downloads. */
object TestOrderFloatingStore {
    private val mutable = MutableStateFlow(TestOrderFloatingSnapshot())
    val snapshot = mutable.asStateFlow()

    fun offer(epoch: String?, item: TestOrderFloatingItem): Boolean {
        var added = false
        SessionEventGate.runIfCurrent(epoch) {
            synchronized(this) {
                val owner = SessionEventGate.snapshot() ?: return@synchronized
                if (!item.eventId.startsWith("test-order-") ||
                    !item.displayId.matches(Regex("App-M\\d{3}"))) return@synchronized
                val state = mutable.value.takeIf { it.epoch == owner.epoch }
                    ?: TestOrderFloatingSnapshot(owner.epoch, owner.phone)
                // FCM redelivery must not reset timing, revive a swiped card, or replay sound.
                if (state.items.any { it.eventId == item.eventId }) return@synchronized
                mutable.value = state.copy(items = state.items + item)
                added = true
            }
        }
        return added
    }

    private fun update(epoch: String?, eventId: String,
                       transform: (TestOrderFloatingItem) -> TestOrderFloatingItem) {
        SessionEventGate.runIfCurrent(epoch) {
            synchronized(this) {
                val state = mutable.value
                if (state.epoch != epoch) return@synchronized
                mutable.value = state.copy(items = state.items.map {
                    if (it.eventId == eventId) transform(it) else it
                })
            }
        }
    }

    fun playing(epoch: String?, eventId: String, value: Boolean) = update(epoch, eventId) {
        if (it.accepted) it else it.copy(playing = value)
    }
    fun unlockAt(epoch: String?, eventId: String, elapsedMs: Long) = update(epoch, eventId) {
        if (it.accepted || it.dismissed || it.acceptUnlockElapsedMs != null) it
        else it.copy(acceptUnlockElapsedMs = elapsedMs)
    }
    fun accepting(epoch: String?, eventId: String, value: Boolean) = update(epoch, eventId) {
        if (it.accepted) it else it.copy(accepting = value)
    }
    fun dismiss(epoch: String?, eventId: String) = update(epoch, eventId) {
        it.copy(dismissed = true)
    }
    fun complete(epoch: String?, eventId: String, acceptedUserId: String, now: Long) =
        // Accepted banner owns terminal presentation; floating card hides immediately.
        update(epoch, eventId) {
            it.copy(playing = false, accepting = false, accepted = true,
                acceptedUserId = acceptedUserId, dismissed = true, expiresAt = now)
        }

    // Cleanup of the OLD session is allowed after logout, but may never clear a NEW one.
    @Synchronized fun remove(epoch: String?, eventId: String) {
        val state = mutable.value
        if (state.epoch != epoch) return
        mutable.value = state.copy(items = state.items.filterNot { it.eventId == eventId })
    }
    @Synchronized fun clear(epoch: String?) {
        if (mutable.value.epoch == epoch) mutable.value = TestOrderFloatingSnapshot()
    }
}
