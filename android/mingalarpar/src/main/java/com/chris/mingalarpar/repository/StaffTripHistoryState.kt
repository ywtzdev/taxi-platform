package com.chris.mingalarpar.repository

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.taxi.core.models.TripRecord
import kotlinx.coroutines.CancellationException

/** On-demand history independent of the meter's bounded realtime cache. */
class StaffTripHistoryState {
    var items by mutableStateOf<List<TripRecord>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(true)
        private set
    var cursor by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun refresh() {
        if (loading) return
        // Keep visible receipts on a failed refresh. Replace only on success.
        loadPage(reset = true)
    }

    suspend fun loadNext() {
        if (loading) return
        if (!hasMore) {
            if (error != null) loadPage(reset = true)
            return
        }
        loadPage(reset = false)
    }

    private suspend fun loadPage(reset: Boolean) {
        if (loading) return
        loading = true
        error = null
        try {
            val page = HistoryPagingRepository.loadTripsPage(
                afterDocumentId = if (reset) null else cursor
            )
            check(!page.hasMore || page.nextCursorDocumentId != null) {
                "History cursor is missing"
            }
            check(reset || cursor == null || page.nextCursorDocumentId != cursor || !page.hasMore) {
                "History cursor did not advance"
            }
            items = ((if (reset) emptyList() else items) + page.items)
                .distinctBy { it.id }.sortedByDescending { it.timestamp }
            cursor = page.nextCursorDocumentId
            hasMore = page.hasMore
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed request is retryable, never equivalent to an empty history.
            error = "ခရီးစဉ်မှတ်တမ်း မဖတ်နိုင်သေးပါ။ ထပ်မံစမ်းပါ။"
        } finally {
            loading = false
        }
    }
}

@Composable
fun rememberStaffTripHistory(): StaffTripHistoryState {
    val state = remember { StaffTripHistoryState() }
    LaunchedEffect(state) { state.loadNext() }
    return state
}
