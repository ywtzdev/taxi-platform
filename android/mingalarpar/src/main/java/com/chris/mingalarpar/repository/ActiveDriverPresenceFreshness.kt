package com.chris.mingalarpar.repository
internal object ActiveDriverPresenceFreshness {
    fun shouldReplace(existingLastUpdated: Long?, incomingLastUpdated: Long): Boolean =
        existingLastUpdated == null || incomingLastUpdated >= existingLastUpdated
}
